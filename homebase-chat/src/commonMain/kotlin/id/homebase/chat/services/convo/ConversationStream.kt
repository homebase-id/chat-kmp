package id.homebase.chat.services.convo

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.auth.ownName
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.publicImageUrl
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.DriveState
import id.homebase.api.sync.FirstLoad
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.data.asLastMessage
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.mapToMessageData
import id.homebase.chat.services.StatusMessage
import id.homebase.chat.services.StatusMessageData
import id.homebase.core.contacts.ContactService
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.core.avatars.ConversationAvatarModel
import id.homebase.core.config.chatLabeledDrive
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.image.HomebaseImageLoader
import id.homebase.core.image.ImageSize
import id.homebase.core.share.ShareCacheStorage
import id.homebase.core.share.ShareConversationCacheWriter
import id.homebase.core.share.ShareDestination
import id.homebase.core.share.ShareableConversation
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.core.util.initials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

// Persisted, version-gated marker for the one-time orphaned-at-rest sweep. Stored
// in the encrypted KeyValue table (UUID namespace 0b01 = recovery/maintenance), so
// it's scoped to the DB/account lifecycle — wiped on logout, gone on reinstall — and
// the sweep correctly re-runs whenever the DB is rebuilt. Bump
// ORPHAN_AT_REST_SWEEP_VERSION to force existing installs to re-sweep exactly once.
private val ORPHAN_SWEEP_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000b0101")
private const val ORPHAN_AT_REST_SWEEP_VERSION = 1
private const val ORPHAN_SWEEP_BOOT_DELAY_MS = 10_000L

// Where the next synced-status scan starts. Held back a day so a message that syncs late still falls
// inside the next window.
private val STATUS_SCAN_WATERMARK_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000b0102")

// Debounce for coalesced unread-count enrichment: a sync burst of triggers collapses into a
// single run after this quiet window. Unread counts aren't latency-critical, so a generous
// window is fine — it just has to settle a sync storm into one full-DB pass. See the
// coalesced-enrichment region in ConversationStream.
private const val UNREAD_ENRICH_DEBOUNCE_MS = 500L

class ConversationStream(
    private val credentialsManager: CredentialsManager,
    private val contactService: ContactService,
    private val ownerSessionRepository: OwnerSessionRepository,
    private val dbm: DatabaseManager,
    private val eventBus: EventBus,
    private val scope: CoroutineScope,
    private val shareCacheWriter: ShareConversationCacheWriter,
    private val imageLoader: HomebaseImageLoader,
    private val cacheStorage: ShareCacheStorage,
    private val optimisticWriter: OptimisticWriter,
    private val optionalDriveActivation: OptionalDriveActivation,
    private val groupChanges: GroupChangesService,
    private val firstLoad: StateFlow<FirstLoad>,
) : ConversationLoader, ConversationParticipantLookup {

    private val chatDrive = chatTargetDrive.alias
    private val _conversations = MutableStateFlow(ConversationsData(dataReady = false))
    private val _shareableConversations = MutableStateFlow<List<ShareableConversation>>(emptyList())
    private var started = false
    private var shareCacheJob: Job? = null

    // Until the session's first load has opened the list, it shows no row it didn't already.
    @Volatile
    private var openedAfterFirstLoad = false

    private fun waitsForFirstLoad() = firstLoad.value != FirstLoad.NotOne && !openedAfterFirstLoad

    private val initialLoad = InitialLoadGate(::waitsForFirstLoad)
    private val groupChangesReader = GroupChangesReader(credentialsManager, dbm)

    /**
     * Conversation ids the user deleted in this app session. The file is still
     * on disk (soft-deleted via archivalStatus=Removed) until the outbox processes
     * the server-side delete, so [loadBasicConversations] would otherwise resurrect
     * a "deleted conversation" placeholder via [ConversationMapper.mapDeletedConversation]
     * on every reload. Tracking the ids here lets us filter them out for the rest
     * of the session. Cleared on app restart (when the outbox should have already
     * hard-deleted them).
     */
    private val deletedIds: MutableSet<Uuid> = mutableSetOf()

    private val mapper: ConversationMapper = ConversationMapper(
        credentialsManager = credentialsManager,
        dbm = dbm
    )

    val conversations: StateFlow<ConversationsData> = _conversations.asStateFlow()

    /** A sync of Chat's has completed in this session: what the server has is here. */
    val syncCompleted: StateFlow<Boolean> = initialLoad.syncCompleted

    val shareableConversations: StateFlow<List<ShareableConversation>> =
        _shareableConversations.asStateFlow()

    // Archived / left / removed threads are counted, matching the per-row unread badge.
    // Gated on hasUnreadCounts: before that pass every item reads 0, and emitting it would
    // blank the app-icon badge on each cold start until the enrichment lands.
    val totalUnreadCount: Flow<Int> = conversations
        .filter { it.enrichment.hasUnreadCounts }
        .map(::sumUnread)
        .distinctUntilChanged()

    /** Latest unread total, or null before the unread enrichment pass has run. */
    fun currentUnreadTotal(): Int? =
        conversations.value.takeIf { it.enrichment.hasUnreadCounts }?.let(::sumUnread)

    // region Recovery: missing or deleted conversation file
    /** Hook for explicit (non-sync) conversation recovery.
     *
     *  Wired in AppModule to ConversationService.recoverConversation().
     *  Live callers:
     *    - [triggerRecoveryForInvalidRows] (post-load reconciliation for
     *      rows whose state is [ConversationState.Invalid]).
     *    - the orphan branch in [processMessageBatchIncrementally] (when an
     *      incoming message references a conversationId with no main file
     *      in the local DB — closes the gap where requireConversation
     *      would otherwise throw on every send/react/markRead).
     *
     *  recoverConversation is local-only today (writes a versionTag=null
     *  placeholder, no outbox enqueue, no peer fan-out), so it is safe to
     *  call from inside a drive-sync batch handler. The historic concerns
     *  about server-write conflicts no longer apply. */
    var onRecoverConversation: (suspend (conversationId: Uuid, originalAuthor: OdinId?) -> Unit)? = null

    /**
     * Hook invoked when the live receive stream observes an incoming
     * [StatusMessage.GroupHealRequested] status. Wired in AppModule to
     * [ConversationService.handleIncomingHealRequest]. Side effect only —
     * does not affect message-list dispatch.
     *
     * The status-message [HomebaseFile] is passed through so the handler can
     * self-destruct it (soft-delete + hard-delete) once cleanup runs.
     */
    var onIncomingHealRequest: (suspend (status: StatusMessageData, sender: OdinId, messageFile: HomebaseFile) -> Unit)? = null

    /**
     * Hook invoked for a received or synced
     * [StatusMessage.EmergencyContactDesignated] status — i.e. the [sender] designated us as one of
     * their emergency contacts. Wired in AppModule to mark the [sender] as an emergency contact on
     * our own contact drive. Side effect only — does not affect message-list dispatch.
     */
    var onEmergencyContactDesignated: (suspend (sender: OdinId, messageFile: HomebaseFile) -> Unit)? = null

    /**
     * Hook invoked for a received or synced
     * [StatusMessage.EmergencyContactRevoked] status — i.e. the [sender] removed us from their
     * emergency circle. Wired in AppModule to clear our can-locate flag for the [sender]. Side effect
     * only — does not affect message-list dispatch.
     */
    var onEmergencyContactRevoked: (suspend (sender: OdinId, messageFile: HomebaseFile) -> Unit)? = null
    // endregion

// region Orphan-recovery: read-path dedup of recover attempts
    // [loadBasicConversations] triggers [onRecoverConversation] for any row
    // that mapped to [ConversationState.Invalid] (the mapper's catch-all for
    // unmappable conversation files — e.g. a 1:1 whose other participant is
    // gone, leaving recipients=[self], which crashes the
    // `participants.first { it != domain }` deref). Recovery is local-only and
    // idempotent; the set is session-scoped so a fresh app launch retries.
    // Within a session the set prevents a recovery → reload → recovery loop
    // if the placeholder write somehow fails silently.
    private val recoveryAttemptedIds = mutableSetOf<Uuid>()

    // One-shot latch for the orphaned-at-rest scan (conversations with messages
    // but no header). Flipped only inside the sequential eventBus.events.collect
    // (the Stopped handler), so a plain var is safe — no atomic needed. Runs once
    // per process, on the first clean chat-drive sync completion.
    private var orphanedAtRestScanDone = false

    // Per session: the first chat-drive Stopped also scans status messages that predate this launch.
    private var statusScanDone = false
    private var statusScanJob: Job? = null
    private var groupChangesScanDone = false

    // Per session: the last sync of Chat's that stopped with files, null until one has. A list held by a first load is
    // loaded for that sync when it opens.
    private class ChatSyncStop(val gotToItsEnd: Boolean)

    @Volatile
    private var lastChatSyncStop: ChatSyncStop? = null

    // A stop left to the opening, and the opening's last look for one, happen one at a time: neither misses the other.
    private val openingLock = Mutex()
    // endregion

    // region Auto-unarchive: incoming message for archived conversation
    /** Called when a message arrives for an archived conversation.
     *  Wired in AppModule to ConversationService.unarchiveConversation(). */
    var onUnarchiveConversation: (suspend (conversationId: Uuid) -> Unit)? = null

    private val autoUnarchiveGate = AutoUnarchiveGate()
    // endregion

    /** Some conversation's preview is due. Wired in AppModule to [ConversationService.writePreviewsSoon]. */
    var onPreviewDue: (suspend () -> Unit)? = null

    private suspend fun writeDuePreviews(before: List<ConversationUiModel>, after: List<ConversationUiModel>) {
        val asked = before.filter { it.previewDue }.mapTo(HashSet()) { it.id }
        if (after.any { it.previewDue && it.id !in asked }) onPreviewDue?.invoke()
    }

    private val askedToClear = MutableStateFlow(emptySet<Uuid>())

    /** Once per conversation and session, until it's started again. */
    private fun clearTextsOfDeleted(conversationFiles: List<HomebaseFile>) {
        val (deleted, others) = conversationFiles.partition { it.isSoftDeleted() }
        val found = deleted.filter { it.isDeletedWithTexts() }.mapNotNull { it.fileMetadata.appData.uniqueId }
        val startedAgain = others.mapNotNullTo(mutableSetOf()) { it.fileMetadata.appData.uniqueId }
        val new = found - askedToClear.getAndUpdate { it - startedAgain + found }
        if (new.isNotEmpty()) scope.launch {
            for (id in new) try {
                optimisticWriter.clearDeletedConversationTexts(chatDrive, id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(e) { "ConversationStream: clearing the texts of deleted $id FAILED: ${e.message}" }
            }
        }
    }

    // region Unread-count dirty bits
    // Conversation IDs whose unread count is suspected stale relative to the
    // DB. Set when a conversation file arrives and its lastRead advanced
    // (peer-device mark-as-read) or when a brand-new conversation appears
    // in memory without an unread baseline. The Stopped handler (drive-sync)
    // and the WebSocket-batch handler each check this set at their respective
    // checkpoints; if non-empty, run [enrichAllConversationsWithUnreadCounts],
    // which clears the set at the top.
    //
    // Only mutated from inside the sequential `eventBus.events.collect { ... }`
    // loop in init and from inside enrichAllConversationsWithUnreadCounts,
    // so no synchronization is needed.
    //
    // All access goes through [markUnreadDirty] / [hasDirtyUnread] /
    // [clearDirtyUnread] so callers don't reach into the set directly.
    private val dirtyUnreadIds = mutableSetOf<Uuid>()

    private fun markUnreadDirty(conversationId: Uuid) {
        dirtyUnreadIds += conversationId
    }

    private fun hasDirtyUnread(): Boolean = dirtyUnreadIds.isNotEmpty()

    private fun clearDirtyUnread() {
        dirtyUnreadIds.clear()
    }
    // endregion

    // region Coalesced unread enrichment
    //
    // A sync burst used to fire one enrichAllConversationsWithUnreadCounts per WebSocket
    // batch / DriveSync-Stopped, each a full-DB GROUP BY + single-writer mirror upsert. With
    // no guard, N triggers spawned N concurrent runs that piled onto the read lane and the
    // writer — measured at 47–131s under heavy sync. Funnel the recurring triggers through a
    // [CoalescingTrigger]: rapid requests collapse to the latest, a short debounce batches a
    // burst, and its single collector runs them one at a time. [enrichMutex] additionally
    // guards against overlap with the ColdLoad direct call in start().
    private val enrichMutex = Mutex()
    private val unreadMentions = UnreadMentionIndex(dbm)
    private val unreadEnrichTrigger = CoalescingTrigger<String>(scope, UNREAD_ENRICH_DEBOUNCE_MS) {
        enrichAllConversationsWithUnreadCounts(it)
    }

    private fun requestUnreadEnrichment(trigger: String) {
        unreadEnrichTrigger.request(trigger)
    }
    // endregion


    // Two paths converge on _conversations:
    //
    // 1) Live updates — WS-push [DataEvent.BatchReceived] events drive incremental
    //    in-memory mutations via processConversationBatchIncrementally /
    //    processMessageBatchIncrementally / GroupChangesService.arrived. This is the
    //    steady-state channel (per-file events from DriveWebSocketUpsertWorker and
    //    in-process OptimisticWriter writes).
    //
    // 2) DriveSync catch-up — [DriveEvent.Stopped] (any termination) for the chat drive
    //    fires the full reload pipeline (loadBasicConversations →
    //    enrichWithLastMessages → conditional
    //    enrichAllConversationsWithUnreadCounts). This is the silent-DriveSync
    //    contract: DriveSync.performSync emits no per-batch BatchReceived events
    //    (DataEvent or DriveEvent) — it just upserts file headers into
    //    DriveMainIndex and signals Stopped, and we converge the in-memory model
    //    from the DB then.
    //
    // The unread-count step in (2) is gated on [hasDirtyUnread] — it's the
    // ~500ms full-DB pass and only materially changes the result when a
    // conversation file's lastRead actually advanced during the round
    // (peer-device mark-as-read echo). The other two steps are unconditional
    // because DriveSync may have changed conversation files, last-messages, or
    // admin membership without touching lastRead.
    init {
        scope.launch { firstLoad.collect { if (it is FirstLoad.Ready) openAfterFirstLoad(it) } }
        scope.launch {
            eventBus.events.collect { event ->
                when (event) {
                    // Logout: drop the previous identity's conversation list so it
                    // doesn't linger on the login screen or bleed into the next
                    // session. The DB is wiped concurrently by logout(); this clears
                    // the in-memory mirror. start() reloads cold on the next login.
                    is BackendEvent.SessionEnded -> reset()
                    is BackendEvent.DriveEvent.Stopped -> {
                        if (event.driveId != chatDrive) return@collect
                        Logger.d("ConversationStream: Stopped(totalCount=${event.totalCount})")
                        noteChatSyncRound(event.result, reloadFollows = event.totalCount > 0)
                        val gotToItsEnd = event.result is BackendEvent.DriveResult.Completed
                        // Silent-DriveSync contract: the chat-drive DriveSync just
                        // landed N files in DriveMainIndex with no per-batch
                        // BatchReceived emits. Reload the conversation list from DB
                        // to converge to the post-sync snapshot — but only when the
                        // round actually upserted records. totalCount=0 means the
                        // cursor was already at HEAD (a common no-op reconnect
                        // catch-up); DB state is unchanged, so the three-step
                        // pipeline would be pure busywork.
                        //
                        // Gate on totalCount > 0 ALONE (not on result == Success).
                        // DriveSync.performSync increments totalCount per batch and
                        // earlier batches' DB writes complete before any later
                        // batch can fail, so Stopped(Aborted, totalCount > 0)
                        // still means real conversation/message/admin rows landed.
                        // Waiting for the next Success round would hide those rows
                        // — and on PermissionDenied there is no next round at all.
                        //
                        // First two steps unconditional (DriveSync may have
                        // changed conversation files, last-messages, or admin
                        // membership without dirtying lastRead). The unread-count
                        // recount goes through [shouldRunUnreadRecountOnStopped]:
                        // pre-fix the gate was `hasDirtyUnread()` alone, which
                        // missed the common case of "BG sync wrote message rows
                        // via QueryBatch" because the dirty bit is only set by
                        // the WS-push code path (BatchReceived ->
                        // processConversationBatchIncrementally). The widened
                        // gate adds `chatDrive && totalCount > 0`, so any
                        // DriveSync round that landed chat rows triggers a
                        // recount — the original asymmetric-badge bug
                        // (homebase.log 2026-06-01 Session 5: warm-swipe +
                        // FCM Frodo + WS-push Sam; Sam bumped via WS, Frodo's
                        // QB-delivered rows never tripped the gate).
                        // Cost: one selectAllUnreadCount (~121-163ms covering-
                        // index pass measured live) per chat-drive Stopped
                        // that carried rows. Cheap; trades a small recurrent
                        // cost for badge correctness.
                        if (event.totalCount > 0) {
                            val isDirty = hasDirtyUnread()
                            val shouldRecount = shouldRunUnreadRecountOnStopped(
                                isChatDrive = true, // filtered above at line 233
                                totalCount = event.totalCount,
                                hasDirtyUnread = isDirty,
                            )
                            Logger.i(tag = "UnreadDiag") {
                                "Stopped recount-gate driveId=${event.driveId} " +
                                    "totalCount=${event.totalCount} " +
                                    "result=${event.result::class.simpleName} " +
                                    "hasDirtyUnread=$isDirty " +
                                    "decision=${if (shouldRecount) "RECOUNT" else "SKIP"}"
                            }
                            groupChangesScanDone = true
                            val leftToTheOpening = openingLock.withLock {
                                lastChatSyncStop = ChatSyncStop(gotToItsEnd)
                                waitsForFirstLoad()
                            }
                            if (!leftToTheOpening) {
                                scope.launch { reloadAfterSync(recount = shouldRecount) { groupChanges.takeInSynced(isAll = gotToItsEnd) } }
                            }
                        }

                        // Nothing synced, but the app may have been closed before it took in the last ones.
                        if (event.totalCount == 0 && !groupChangesScanDone) {
                            groupChangesScanDone = true
                            scope.launch { reload(groupChanges.takeInSynced(isAll = gotToItsEnd)) }
                        }

                        // One-shot, once per process: after the chat drive's initial sync
                        // has cleanly drained (so a missing header is genuinely missing, not
                        // mid-download), scan for conversations that have messages but no
                        // header — "orphaned at rest" (e.g. a 1:1 whose header is gone from
                        // both the server and local DB; it has no broken row for the
                        // Invalid-row path to flag, and no incoming message for the live
                        // orphan path to catch, so it falls through every other net).
                        // Deliberately NOT gated on totalCount > 0: such orphans are
                        // pre-existing, and the common cold-start case is a no-op (cursor
                        // already at HEAD, totalCount == 0). Fire-and-forget; never blocks.
                        if (gotToItsEnd && !orphanedAtRestScanDone) {
                            orphanedAtRestScanDone = true
                            sweepOrphanedAtRestOnce()
                        }

                        // Cold sync lands status messages without a BatchReceived.
                        if (event.totalCount > 0 || !statusScanDone) {
                            val firstOfSession = !statusScanDone
                            statusScanDone = true
                            dispatchSyncedStatusMessages(afterBootDelay = firstOfSession, isAll = gotToItsEnd)
                        }
                    }

                    // A first sync writes the conversations before it asks for any message.
                    is BackendEvent.DriveEvent.Progress ->
                        if (event.driveId == chatDrive && !_conversations.value.dataReady && !waitsForFirstLoad()) {
                            runGuardedInitialLoad(onFailure = {}) { loadBasicConversations() }
                        }

                    is BackendEvent.OutboxEvent.OptimisticRollback ->
                        if (event.driveId == chatDrive) event.groupId?.let { refreshRow(it, ::showLastMessageAgain) }

                    is BackendEvent.DataEvent.BatchReceived -> {
                        if (event.driveId != chatDrive) return@collect
                        // Every BatchReceived is a live event from the WS push path
                        // (DriveWebSocketUpsertWorker or its in-process analog
                        // OptimisticWriter). DriveSync.performSync is silent — the
                        // matching DriveEvent.Stopped(totalCount > 0) above does a full DB
                        // reload to cover that path.
                        val conversationFiles =
                            event.batchData.filter {
                                it.fileMetadata.appData.fileType ==
                                        ChatProtocol.ConversationFileType
                            }
                        val messageFiles =
                            event.batchData.filter {
                                it.fileMetadata.appData.fileType ==
                                        ChatProtocol.MessageFileType
                            }
                        Logger.d(
                            "ConversationStream: BatchReceived " +
                                    "${event.batchData.size} files " +
                                    "(conversations=${conversationFiles.size}, messages=${messageFiles.size})"
                        )

                        val changedGroups = groupChanges.arrived(event.batchData)

                        if (conversationFiles.isNotEmpty())
                            processConversationBatchIncrementally(conversationFiles)

                        reload(changedGroups)

                        if (messageFiles.isNotEmpty())
                            processMessageBatchIncrementally(messageFiles)
                    }

                    // Started is a state-machine signal we don't act on.
                    else -> {}
                }
            }
        }
    }

    private suspend fun resolveDisplayName(odinId: OdinId): String =
        contactService.displayNameOf(odinId, credentialsManager.requireActiveDomain(), ownerSessionRepository.user.value?.ownName)

    private suspend fun processMessageBatchIncrementally(messageFiles: List<HomebaseFile>) {
        if (messageFiles.isEmpty()) throw IllegalArgumentException("It can't be empty")

        // First: a heal request takes itself away once it's handled.
        reload(groupChanges.receive(messageFiles))

        dispatchStatusMessages(
            messageFiles,
            onIncomingHealRequest,
            onEmergencyContactDesignated,
            onEmergencyContactRevoked,
        )

        // For each file in the batch, map to model (fetch last message from DB if needed).
        // Keep the original HomebaseFile alongside the mapped MessageUiModel so we can
        // pull the SQL-faithful userDate via `file.sqlUserDateMs()` — `MessageUiModel.userDate`
        // is clamped to `transitCreated` for display and can underrun the SQL column.
        val incoming = ArrayList<Pair<HomebaseFile, MessageUiModel>>(messageFiles.size)
        for (file in messageFiles) {
            val mapped = mapToMessageData(file, credentialsManager, ::resolveDisplayName)
            if (mapped != null) incoming.add(file to mapped)
        }

        // Process every incoming event — no by-id de-dupe. The chat-drive WS can
        // legitimately deliver two *distinct* events for one logical write (e.g. a
        // reaction emits fileModified + statisticsChanged with the same uniqueId);
        // collapsing by id would silently drop a real event. Re-processing a
        // same-id event is safe here: each branch below re-reads
        // `matchingConversation` from live `_conversations.value`, so unarchive /
        // revive / orphan-placeholder no-op on the second pass, and the unread bump
        // is guarded by `sqlUserDate <= latestMessageTimestamp` in
        // [applyIncomingMessageBump], so re-emits carrying the original message's
        // userDate never double-count.
        for ((file, m) in incoming) {
            val matchingConversation = _conversations.value.items.find { it.id == m.conversationId }

            // Drop messages for conversations the user has left or been removed from
            if (matchingConversation?.conversationState == ConversationState.Left
                || matchingConversation?.conversationState == ConversationState.Removed
            ) continue

            // region Auto-unarchive: Signal-style unarchive on incoming message
            if (matchingConversation?.conversationState == ConversationState.Archived) {
                // A status message (rename, join, leave) or a card action reply is not re-engagement.
                if (!m.leavesConversationRow && !m.isAuthoredBy(credentialsManager.getActiveDomain())) {
                    Logger.i("ConversationStream: unarchiving conversation ${m.conversationId} due to incoming message from ${m.originalAuthor}")
                    val unarchived = matchingConversation.copy(
                        conversationState = ConversationState.Active,
                        archivedAt = null,
                    )
                    _conversations.value = _conversations.value.copy(
                        items = _conversations.value.items.map { if (it.id == unarchived.id) unarchived else it }
                    )
                    scope.launch {
                        try {
                            onUnarchiveConversation?.invoke(m.conversationId)
                        } catch (e: Exception) {
                            Logger.e(e) { "ConversationStream: failed to unarchive conversation ${m.conversationId}: ${e.message}" }
                        }
                    }
                }
                // Fall through to updateConversationFromNewMessage below (don't continue)
            }
            // endregion

            // region Recovery: revive deleted conversation on new incoming message
            // Compare server-stamped *created* timestamp against the conversation's
            // last-updated time. Using `created` (not `modified`) because the delete
            // operation itself can bump `modified` on existing messages, causing a
            // false-positive revival.
            if (matchingConversation?.conversationState == ConversationState.Deleted) {
                val messageCreated = m.created
                if (messageCreated <= matchingConversation.fileUpdated) {
                    Logger.d("ConversationStream: skipping old message for deleted conversation ${m.conversationId} (msgCreated=$messageCreated <= convoUpdated=${matchingConversation.fileUpdated})")
                    continue
                }
                Logger.i("ConversationStream: new message for deleted conversation ${m.conversationId} from=${m.originalAuthor} (msgCreated=$messageCreated > convoUpdated=${matchingConversation.fileUpdated}), reviving")
                // Flip state to Active in memory so it reappears in the UI immediately
                val revived = matchingConversation.copy(conversationState = ConversationState.Active)
                _conversations.value = _conversations.value.copy(
                    items = _conversations.value.items.map { if (it.id == revived.id) revived else it }
                )
                updateConversationFromNewMessage(revived, m, file.sqlUserDateMs())

                // Intentionally do NOT trigger server-side recovery here. A
                // drive-sync batch handler is the wrong place to enqueue
                // outbox items — see the orphan branch below for the full
                // rationale. If the server keeps delivering messages for a
                // locally-deleted conversation, that conversation is
                // already alive server-side; we simply re-align local state
                // to match.
                continue
            }
            // endregion

            if (matchingConversation == null) {
                // Determine 1:1 vs group so the placeholder has a useful avatar.
                // Use sender (not originalAuthor) for the XOR test — for forwarded
                // messages those differ and originalAuthor is content provenance,
                // not the wire-level counterparty.
                val activeDomain = credentialsManager.getActiveDomain()
                val isOneToOne = activeDomain != null && m.isOneToOne(activeDomain)

                val placeholderAvatar = if (isOneToOne) {
                    ConversationAvatarModel(
                        type = ConversationAvatarModel.Type.Connection,
                        odinId = m.sender,
                        initials = m.sender?.domainName?.initials(),
                    )
                } else {
                    ConversationAvatarModel(type = ConversationAvatarModel.Type.GroupFallback)
                }

                val placeholderParticipants = if (isOneToOne) {
                    listOfNotNull(activeDomain, m.sender).distinct()
                } else {
                    emptyList()
                }

                val emptyConversation =
                    ConversationUiModel(
                        id = m.conversationId,
                        name = "Conversation missing...",
                        latestMessageTimestamp = Instant.fromEpochMilliseconds(file.sqlUserDateMs()),
                        admins = (if (m.originalAuthor == null) emptySet() else setOf(m.originalAuthor)),
                        unreadCount = 0,
                        avatarTiny = null,
                        avatarInitials = "",
                        participants = placeholderParticipants,
                        lastRead = UnixTimeUtc(0).toInstant(),
                        avatarModel = placeholderAvatar,
                        isGroup = !isOneToOne
                    ).withNewestMessage(m.asLastMessage(UnixTimeUtc(file.sqlUserDateMs()), activeDomain))

                // region Placeholder: conversation file not yet synced
                // Insert a UI placeholder so the message is visible now.
                // We intentionally do NOT enqueue a server-side write from
                // here — that path historically produced spurious
                // "File already exists with ClientUniqueId" conflicts
                // (when the real conversation file is simply later in the
                // sync order) and "Cannot transfer to yourself" rejections
                // (when originalAuthor == self for groups we started).
                //
                // We DO trigger [onRecoverConversation] (local-only — writes a
                // versionTag=null placeholder via
                // OptimisticWriter.writeLocalOnlyConversationPlaceholder, no
                // outbox enqueue, no peer fan-out). This closes the gap that
                // used to leave a user with messages arriving for a
                // conversation whose main file was missing from local DB:
                // requireConversation would throw on every send/react/markRead
                // because getConversationHomebaseFile returned null. Wiring
                // the local-only recovery here gives us a DB row immediately,
                // so requireConversation succeeds and the heal flow can take
                // over if the canonical author is online.
                //
                // Self-healing for the in-memory UI is unchanged:
                //   1. If the real conversation file exists on the server
                //      (the common case), it will arrive in a later sync
                //      batch and replace this placeholder via
                //      processConversationBatchIncrementally →
                //      updateConversation.
                //   2. If the server truly lacks the file, the local-only
                //      placeholder written by recoverConversation persists
                //      until a peer push from a member who has the file
                //      restores it.
                Logger.w("ConversationStream: orphaned conversation ${m.conversationId} from=${m.originalAuthor} isOneToOne=$isOneToOne, creating placeholder")
                insertNewConversation(emptyConversation)

                // Fire-and-forget local-only recovery. recoveryAttemptedIds
                // dedups within a session — exactly one attempt per missing
                // conversation, matching triggerRecoveryForInvalidRows
                // (line 841). The recover lambda may be null (DI not wired
                // for tests / before AppModule binds it).
                val recover = onRecoverConversation
                if (recover != null && recoveryAttemptedIds.add(m.conversationId)) {
                    val convoId = m.conversationId
                    val originalAuthor = m.originalAuthor
                    Logger.i(tag = "OrphanRecovery") {
                        "ConversationStream: triggering recoverConversation from orphan branch " +
                            "convoId=$convoId originalAuthor=${originalAuthor?.domainName} sender=${m.sender?.domainName} isOneToOne=$isOneToOne"
                    }
                    scope.launch {
                        try {
                            recover(convoId, originalAuthor)
                            Logger.i(tag = "OrphanRecovery") {
                                "ConversationStream: orphan-branch recoverConversation completed convoId=$convoId"
                            }
                        } catch (t: Throwable) {
                            Logger.e(throwable = t, tag = "OrphanRecovery") {
                                "ConversationStream: orphan-branch recoverConversation FAILED convoId=$convoId — " +
                                    "in-memory placeholder will keep the message visible but requireConversation may still throw on send"
                            }
                        }
                    }
                } else if (recover == null) {
                    Logger.d(tag = "OrphanRecovery") {
                        "ConversationStream: orphan branch — onRecoverConversation not wired, skipping local-only recovery for ${m.conversationId}"
                    }
                }
                // endregion
            } else {
                updateConversationFromNewMessage(matchingConversation, m, file.sqlUserDateMs())
            }
        }

        // Sort by descending timestamp (adjust based on your UI needs)
        val sortedList = _conversations.value.items.sortedByDescending { it.latestMessageTimestamp }
        _conversations.value = _conversations.value.copy(
            dataReady = _conversations.value.dataReady || (sortedList.isNotEmpty() && !waitsForFirstLoad()),
            items = sortedList,
        )

        // Diagnostic for the asymmetric-badge investigation (plan
        // snazzy-frolicking-crown). End-of-batch snapshot of every
        // conversation touched by this batch, so a later enrichUnreadLocked
        // overwrite that drops the badge can be correlated against the
        // value the in-memory bump actually landed on. The existing
        // `unread++` log at line 620 only fires when the count rose; this
        // covers the no-bump-but-touched case (e.g. suppressed by
        // `sqlUserDate <= existing.latestMessageTimestamp`).
        val touchedIds = incoming.map { it.second.conversationId }.distinct()
        for (id in touchedIds) {
            val c = sortedList.firstOrNull { it.id == id } ?: continue
            Logger.d(tag = "UnreadDiag") {
                "batchDone convo=$id unreadCount=${c.unreadCount} " +
                    "latestMessageMs=${c.latestMessageTimestamp.toEpochMilliseconds()} " +
                    "lastReadMs=${c.lastRead.toEpochMilliseconds()}"
            }
        }
    }

    /**
     * @param sqlUserDateMs Authoritative `DriveMainIndex.userDate` of the
     *   incoming message file (epoch ms). Used as the source of truth for the
     *   conversation's `latestMessageTimestamp` so it stays in lock-step with
     *   `selectAllUnreadCount`. The clamped `m.userDate` is correct for
     *   display but can underrun the SQL value.
     *
     * Writes the message-preview fields and the bumped [unreadCount]
     * directly to [_conversations]. Does NOT route through
     * [updateConversation] — that helper is designed for whole-file
     * refreshes and explicitly preserves `existing.unreadCount` (because
     * incoming-from-file always maps with `unreadCount=0`). Routing this
     * path through it silently drops the bump; the bug was masked while
     * `Stopped` always re-ran [enrichAllConversationsWithUnreadCounts]
     * but is no longer masked now that the dirty-bit gates the post-sync
     * recount.
     *
     * The map callback reads `existing` (live state) instead of the
     * captured `c` parameter so consecutive bumps for the same
     * conversation in one batch are additive — each iteration of the
     * caller's loop sees the previous iteration's write.
     */
    private suspend fun updateConversationFromNewMessage(
        c: ConversationUiModel,
        m: MessageUiModel,
        sqlUserDateMs: Long,
    ) {
        if (m.leavesNoTrace) return showLastActiveMessage(c.id, removedAtMs = sqlUserDateMs)
        val sqlUserDate = Instant.fromEpochMilliseconds(sqlUserDateMs)
        val domain = credentialsManager.getActiveDomain()

        val current = _conversations.value
        val updated = applyIncomingMessageBump(
            items = current.items,
            targetConversationId = c.id,
            m = m,
            sqlUserDate = sqlUserDate,
            activeDomain = domain,
        ) ?: return

        // Log the unread bump for the touched conversation, if any. We
        // diff before-vs-after rather than recomputing the increment
        // here so the log never disagrees with the persisted state.
        val before = current.items.firstOrNull { it.id == c.id }
        val after = updated.firstOrNull { it.id == c.id }
        if (before != null && after != null && after.unreadCount > before.unreadCount) {
            Logger.d("ConversationStream: unread++ convo=${c.id} count=${after.unreadCount}")
        }

        _conversations.value = current.copy(items = updated)
        writeDuePreviews(current.items, updated)
    }

    /** One that arrived meanwhile is left to its own event, which counts it. */
    private suspend fun showLastMessageAgain(conversationId: Uuid) {
        val newest = mapper.lastMessageHere(getConversationById(conversationId) ?: return)
        val before = _conversations.value.items
        val shown = before.firstOrNull { it.id == conversationId }?.newestMessage ?: return
        if (newest != null && newest.at >= shown.at) return
        updateConversation(conversationId) { row ->
            if (row.newestMessage != shown) return@updateConversation row
            val lastAt = UnixTimeUtc.later(newest?.at, row.storedPreview?.at)?.toInstant()
            row.withNewestMessage(newest).copy(latestMessageTimestamp = lastAt ?: row.latestMessageTimestamp)
        }
        writeDuePreviews(before, _conversations.value.items)
        // The one before it wasn't counted if it arrived after the removed one was written.
        refreshUnreadCount(conversationId)
    }

    private suspend fun showLastActiveMessage(conversationId: Uuid, removedAtMs: Long) {
        val (msg, userDateMs) = lastActiveMessage(conversationId)
        val domain = credentialsManager.getActiveDomain()
        val before = _conversations.value.items
        val after = _conversations.updateAndGet { current ->
            current.copy(
                items = current.items.map {
                    if (it.id == conversationId) it.withLastActiveMessage(msg, userDateMs, domain, removedAtMs) else it
                },
            )
        }
        writeDuePreviews(before, after.items)
    }

    /** An opened chat, its newest messages here now, gets a preview if its file has none: one last read before apps kept them. */
    suspend fun onConversationFilled(conversationId: Uuid) {
        val conversation = getConversationById(conversationId) ?: return
        if (conversation.storedPreview != null) return
        val newest = mapper.lastMessageHere(conversation) ?: return
        val before = _conversations.value.items
        updateConversation(conversationId) {
            val known = it.newestMessage
            when {
                it.storedPreview != null -> it
                // One that arrived since is newer than what was read above.
                known != null && known.at >= newest.at -> it.copy(previewDue = true)
                else -> it.withNewestMessage(newest).copy(previewDue = true)
            }
        }
        writeDuePreviews(before, _conversations.value.items)
    }

    /** One sync can bring an edit or deletion of the message a conversation file has, and a newer one. */
    private suspend fun correctStoredPreviews(domain: OdinId) {
        val before = _conversations.value.items
        for (row in before) {
            val at = row.storedPreview?.at?.takeIf { it != row.newestMessage?.at } ?: continue
            val message = mapper.messageSentAt(row.id, at) ?: continue
            updateConversation(row.id) {
                if (message.leavesNoTrace) it.withNewestMessage(it.newestMessage, removedAt = at)
                else it.withNewestMessage(it.newestMessage, heard = message.asLastMessage(at, domain))
            }
        }
        writeDuePreviews(before, _conversations.value.items)
    }

    private suspend fun lastActiveMessage(conversationId: Uuid): Pair<MessageUiModel?, Long?> {
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return null to null
        val last = dbm.chatReadCount.selectLastActiveMessage(identityId, conversationId) ?: return null to null
        return mapToMessageData(last.first, credentialsManager) to last.second
    }

    override suspend fun loadConversation(conversationId: Uuid) {
        val c = credentialsManager.requireActiveCredentials()

        val conversationFile = dbm.driveMainIndex.selectHomebaseFileByUnique(
            c.getIdentityId(), chatDrive, conversationId
        ) ?: return

        val incoming = mapper.mapLoadedConversation(conversationFile)
        val existing = _conversations.value.items.find { it.id == conversationId }
        if (existing == null) {
            insertNewConversation(incoming)
            writeDuePreviews(before = emptyList(), after = listOf(incoming))
        } else {
            updateConversation(existing, incoming)
            writeDuePreviews(before = listOf(existing), after = _conversations.value.items.filter { it.id == conversationId })
        }
    }

    private suspend fun reload(conversationIds: Set<Uuid>) = conversationIds.forEach { refreshRow(it, ::loadConversation) }

    /** One that fails must not end the event collector. */
    private suspend fun refreshRow(conversationId: Uuid, refresh: suspend (Uuid) -> Unit) {
        try {
            refresh(conversationId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(e) { "ConversationStream: reloading $conversationId FAILED: ${e.message}" }
        }
    }

    override suspend fun removeConversation(conversationId: Uuid) {
        val current = _conversations.value
        if (current.items.none { it.id == conversationId }) return
        _conversations.value = current.copy(
            items = current.items.filterNot { it.id == conversationId }
        )
    }

    private suspend fun processConversationBatchIncrementally(
        conversationFiles: List<HomebaseFile>,
    ) {
        clearTextsOfDeleted(conversationFiles)

        // For each file in the batch, map to model (fetch last message from DB if needed)
        val incomingConversations =
            conversationFiles.map { file ->
                mapper.mapToConversationUi(file, null)
            }

        for (c in incomingConversations) {
            val matchingConversation = _conversations.value.items.find { it.id == c.id }
            if (matchingConversation == null) {
                // Brand-new in-memory conversation — we have no unread baseline
                // yet, so mark dirty so the next checkpoint recounts.
                insertNewConversation(c)
                markUnreadDirty(c.id)
            } else {
                // lastRead advanced ⇒ peer-device mark-as-read echo. Anything
                // else the file carries (name, participants, lastMessage)
                // does not affect unread count. Compare BEFORE updateConversation
                // runs — that helper merges lastRead with `max(existing, incoming)`
                // and would erase the delta we're testing for.
                if (c.lastRead > matchingConversation.lastRead) {
                    markUnreadDirty(c.id)
                }
                updateConversation(matchingConversation, c)
            }
        }

        // Sort by descending timestamp (adjust based on your UI needs)
        val sortedList = _conversations.value.items.sortedByDescending { it.latestMessageTimestamp }
        _conversations.value = _conversations.value.copy(items = sortedList)

        // Skip while the cold-load pipeline hasn't run its own enrich yet.
        // During initial sync, every conversation file streams in via this
        // path; the end-of-start() enrich
        // (`enrichAllConversationsWithUnreadCounts(trigger = "ColdLoad")`)
        // flips `hasUnreadCounts` once cold-load is done. Only after that
        // should per-batch arrivals drive enrichment.
        if (!_conversations.value.enrichment.hasUnreadCounts) return

        // Every BatchReceived is a live WS-push event (DriveSync is silent).
        // There's no Started/Stopped envelope to defer to — this batch IS the
        // whole event. If anything dirtied an unread count, run enrichAll now.
        if (hasDirtyUnread()) {
            requestUnreadEnrichment("WebSocketBatch")
        }
    }

    private fun insertNewConversation(conversation: ConversationUiModel) {
        _conversations.update { it.withInserted(conversation) }
    }

    private fun updateConversation(
        existing: ConversationUiModel,
        incoming: ConversationUiModel
    ) {
        // All value reconciliation (state stickiness, exitedAt, lastRead/dirty,
        // structural-vs-preview field ownership) lives in the pure
        // [mergeConversationFileUpdate]; this method keeps only the side effects.
        val merged = mergeConversationFileUpdate(existing = existing, incoming = incoming)

        updateConversation(existing.id) { merged }

        // What was sent after we left no longer shows and counts, or does again.
        if (existing.exitedAt != merged.exitedAt) scope.launch {
            try {
                enrichWithLastMessages()
                requestUnreadEnrichment("ExitChanged")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(e) { "ConversationStream: refresh after leaving or rejoining FAILED: ${e.message}" }
            }
        }
    }

    // region Cold-load pipeline — MANDATORY + ENRICHMENT phases
    //
    // The full conversation list load is split into two layers:
    //
    //   1. MANDATORY — [loadBasicConversations] runs one simple SELECT and
    //      flips `dataReady=true`. This is the fast first-paint path.
    //
    //   2. ENRICHMENT — two `enrichWithX` passes run sequentially after
    //      the basic emit. Each pass patches a subset of fields on the
    //      rows already in `_conversations`, then flips its flag on
    //      [EnrichmentState]. Passes are independently skippable, safe to
    //      retry, and must never block the basic emit.
    //
    // Orchestration lives in [start].

    /**
     * MANDATORY — basic conversation load. Runs one simple SELECT against
     * the `DriveMainIndex` table and produces [ConversationUiModel]s with
     * only the fields required to render the list.
     *
     * Flips `dataReady=true` on the StateFlow. Preserves any in-memory
     * `Left` state for conversations that already had it (those can exist
     * from a prior session or an optimistic update that hasn't been
     * reconciled with the server file yet).
     *
     * Do not add DB calls, network calls, or per-row fan-out here —
     * anything optional belongs in an `enrichWithX` pass. This is the
     * fast first-paint path; every added cost here delays tap-to-render
     * latency on cold start.
     */
    private suspend fun loadBasicConversations(atStart: Boolean = false) {
        val startedAt = Clock.System.now().toEpochMilliseconds()
        val c = credentialsManager.requireActiveCredentials()

        val roundsRead = initialLoad.roundsWithRows
        val files = dbm.chatReadCount.selectAllConversations(c.getIdentityId())
        val afterQuery = Clock.System.now().toEpochMilliseconds()

        val groups = groupChangesReader.loadAll(files)

        val (disk, sources) = files
            // Locally-deleted conversations stay on disk (soft-deleted) until the
            // outbox processes the server-side delete; without this filter the
            // mapper would resurrect a "deleted conversation" placeholder for them
            // on every reload. See [onConversationDeleted].
            .filterNot { it.fileMetadata.appData.uniqueId in deletedIds }
            .mapNotNull { file ->
                // [ConversationMapper.mapToBasic] re-throws JVM `Error`s
                // (NoClassDefFoundError, LinkageError, OOM, …) instead of
                // routing them through the Invalid placeholder + recovery
                // path, because those errors are environment problems —
                // they have nothing to do with the file's content. Catch
                // them here and SKIP the row: leave the conv-file on disk
                // untouched, do not write a placeholder, do not delete it.
                // The next reload (or app restart with the env fixed) will
                // map it correctly. Surfacing a stale env error as "your
                // data is corrupt" is what mass-overwrote real conv-files
                // with placeholders during the missing-ImageSize incident.
                val ui = try {
                    mapper.mapToBasic(file, groups[file.fileMetadata.appData.uniqueId])
                } catch (e: Error) {
                    Logger.e(throwable = e, tag = "ConvListPerf") {
                        "loadBasicConversations: JVM error mapping fileId=${file.fileId} " +
                            "uniqueId=${file.fileMetadata.appData.uniqueId} — SKIPPING this row " +
                            "(file untouched on disk; recovery NOT triggered). " +
                            "Likely a runtime/classpath issue, not file corruption."
                    }
                    return@mapNotNull null
                }
                ui to file
            }
            .unzip()

        // Reconcile against the list as it is at write time, not before the query: a row
        // inserted or advanced while the query ran (a notification's Mark as read) must survive.
        // Rows the device had when the session began are never held back by a first load, then or later.
        if (atStart && disk.isNotEmpty()) openedAfterFirstLoad = true
        lateinit var reload: ReloadedRows
        _conversations.update { current ->
            reload = reloadedRows(current.items, disk)
            initialLoad.loaded(reload.items, current.dataReady, roundsRead)
        }
        _conversations.update(initialLoad::settle)
        reload.remoteLastReadAdvancedIds.forEach(::markUnreadDirty)
        val basic = reload.items

        Logger.i(tag = "ConvListPerf") {
            "loadBasicConversations end-to-end=${Clock.System.now().toEpochMilliseconds() - startedAt}ms " +
                    "(query=${afterQuery - startedAt}ms map=${Clock.System.now().toEpochMilliseconds() - afterQuery}ms) " +
                    "items=${basic.size}"
        }

        // Trigger orphan recovery for any row that landed in the Invalid
        // placeholder. Fire-and-forget on the existing scope: do NOT block
        // the basic emit, do NOT await — recoverConversation writes a local
        // placeholder file and re-syncs the row, which arrives back via the
        // normal drive-sync → reload path.
        triggerRecoveryForInvalidRows(basic.zip(sources))
        clearTextsOfDeleted(files)
    }

    private fun triggerRecoveryForInvalidRows(
        basicWithSource: List<Pair<ConversationUiModel, id.homebase.api.client.drives.HomebaseFile>>,
    ) {
        val recover = onRecoverConversation ?: return
        val toRecover = mutableListOf<Pair<Uuid, OdinId?>>()
        for ((ui, file) in basicWithSource) {
            if (ui.conversationState != ConversationState.Invalid) continue
            val convoId = file.fileMetadata.appData.uniqueId ?: continue
            if (!recoveryAttemptedIds.add(convoId)) continue
            toRecover.add(convoId to file.fileMetadata.originalAuthor)
        }
        for ((convoId, originalAuthor) in toRecover) {
            scope.launch {
                try {
                    Logger.w(tag = "OrphanRecovery") {
                        "loadBasicConversations: triggering recoverConversation for Invalid row " +
                                "convoId=$convoId originalAuthor=${originalAuthor?.domainName}"
                    }
                    recover(convoId, originalAuthor)
                } catch (t: Throwable) {
                    Logger.e(throwable = t, tag = "OrphanRecovery") {
                        "loadBasicConversations: recoverConversation failed for convoId=$convoId — " +
                                "placeholder will keep showing until next session retry"
                    }
                }
            }
        }
    }

    /** Heal requests aren't replayed from sync: that would re-run old heals after an upgrade. */
    private fun dispatchSyncedStatusMessages(afterBootDelay: Boolean, isAll: Boolean) {
        val onDesignated = onEmergencyContactDesignated
        val onRevoked = onEmergencyContactRevoked
        if (onDesignated == null && onRevoked == null) return
        if (statusScanJob?.isActive == true) return
        statusScanJob = scope.launch {
            try {
                if (afterBootDelay) delay(ORPHAN_SWEEP_BOOT_DELAY_MS)
                val identityId = credentialsManager.requireActiveCredentials().getIdentityId()
                scanSyncedStatusMessages(dbm, identityId, chatDrive, STATUS_SCAN_WATERMARK_KEY, atFirst = null, isAll = isAll) { files ->
                    dispatchStatusMessages(files, onHealRequested = null, onDesignated, onRevoked)
                }
            } catch (e: Exception) {
                Logger.e(e) { "ConversationStream: synced status scan FAILED: ${e.message}" }
            }
        }
    }

    /**
     * Once-ever gate for the orphaned-at-rest recovery. Runs the sweep a single
     * time per DB lifetime: deferred past the contended boot window, gated on a
     * persisted KeyValue version flag (so it re-runs only if the DB is rebuilt —
     * KeyValue is wiped on logout — or if [ORPHAN_AT_REST_SWEEP_VERSION] is bumped).
     * Fire-and-forget; never blocks. All orphan logic lives here, not in the
     * [BackendEvent.DriveEvent.Stopped] handler.
     */
    private fun sweepOrphanedAtRestOnce() {
        val recover = onRecoverConversation ?: return
        scope.launch {
            try {
                // Off the boot window: the initial list mapping + WS connect both
                // hit the single SQLite connection (see the SQLITE_BUSY / WS-drop at
                // startup). Orphan recovery isn't urgent.
                delay(ORPHAN_SWEEP_BOOT_DELAY_MS)

                val storedVersion = readOrphanSweepVersion()
                if (storedVersion >= ORPHAN_AT_REST_SWEEP_VERSION) {
                    Logger.d(tag = "OrphanAtRest") {
                        "sweep already done (storedVersion=$storedVersion) — skipping"
                    }
                    return@launch
                }

                val recovered = recoverOrphanedAtRestConversations(recover)

                // Mark done ONLY after a clean sweep, so a failure retries next launch.
                dbm.keyValue.upsertValue(
                    ORPHAN_SWEEP_KEY,
                    encodeOrphanSweepVersion(ORPHAN_AT_REST_SWEEP_VERSION),
                )
                Logger.i(tag = "OrphanAtRest") {
                    "sweep complete: recovered=$recovered, marked version=$ORPHAN_AT_REST_SWEEP_VERSION"
                }
            } catch (e: Exception) {
                Logger.e(e) {
                    "ConversationStream: orphaned-at-rest sweep FAILED (will retry next launch): ${e.message}"
                }
            }
        }
    }

    /**
     * Scans for conversations that have live messages but no header, and recovers
     * each via [recover] — rebuilding a real 1:1 when a non-self counterparty is
     * known (otherwise recoverConversation falls back to a "1:1 repair" group).
     * Returns the number recovered. The scan's NOT-EXISTS-header filter naturally
     * skips any conversation the live orphan path already healed this session.
     */
    private suspend fun recoverOrphanedAtRestConversations(
        recover: suspend (conversationId: Uuid, originalAuthor: OdinId?) -> Unit,
    ): Int {
        val c = credentialsManager.requireActiveCredentials()
        val selfDomain = credentialsManager.requireActiveDomain().domainName
        val orphans = dbm.chatReadCount.selectOrphanedAtRestConversations(c.getIdentityId(), selfDomain)
        if (orphans.isEmpty()) {
            Logger.i(tag = "OrphanAtRest") { "orphaned-at-rest scan: none found" }
            return 0
        }
        Logger.w(tag = "OrphanAtRest") {
            "orphaned-at-rest scan: ${orphans.size} conversation(s) have messages but no header — recovering: " +
                orphans.joinToString(separator = "; ") {
                    "convoId=${it.conversationId} msgs=${it.messageCount} " +
                        "counterparty=${it.counterpartyAuthor ?: "unknown(self-only)"}"
                }
        }
        var recovered = 0
        for (orphan in orphans) {
            val counterparty = orphan.counterpartyAuthor?.let { runCatching { OdinId(it) }.getOrNull() }
            try {
                recover(orphan.conversationId, counterparty)
                recovered++
            } catch (t: Throwable) {
                Logger.e(throwable = t, tag = "OrphanAtRest") {
                    "recover failed for convoId=${orphan.conversationId}: ${t.message}"
                }
            }
        }
        return recovered
    }

    /** Reads the persisted orphaned-at-rest sweep version (0 when never run). */
    private suspend fun readOrphanSweepVersion(): Int {
        val bytes = runCatching { dbm.keyValue.selectByKey(ORPHAN_SWEEP_KEY)?.data_ }.getOrNull() ?: return 0
        if (bytes.size != 4) return 0
        return (bytes[0].toInt() and 0xFF shl 24) or
            (bytes[1].toInt() and 0xFF shl 16) or
            (bytes[2].toInt() and 0xFF shl 8) or
            (bytes[3].toInt() and 0xFF)
    }

    private fun encodeOrphanSweepVersion(value: Int): ByteArray = byteArrayOf(
        (value ushr 24).toByte(),
        (value ushr 16).toByte(),
        (value ushr 8).toByte(),
        value.toByte(),
    )

    /**
     * ENRICHMENT — patches `newestMessage` on the already-loaded
     * rows by running `selectAllConversationPlusLastMessage` (JOIN against
     * the message index) and applying each last message via
     * [ConversationMapper.applyLastMessage].
     *
     * Safe to defer, safe to skip, safe to retry on failure — the result
     * is either improved rows or no change. Never block the basic emit
     * on this.
     *
     * Runs after [loadBasicConversations]. Flips `enrichment.hasLastMessages`.
     */
    private suspend fun enrichWithLastMessages() {
        val startedAt = Clock.System.now().toEpochMilliseconds()
        val c = credentialsManager.requireActiveCredentials()
        val domain = credentialsManager.requireActiveDomain()

        val rows = dbm.chatReadCount.selectAllConversationPlusLastMessage(c.getIdentityId())
        val afterQuery = Clock.System.now().toEpochMilliseconds()

        // Carry the SQL `msgUserDate` (DriveMainIndex.userDate) alongside the
        // file. The conversation list's `latestMessageTimestamp` must use this
        // SQL value, not the clamped `MessageUiModel.userDate`, so it stays in
        // lock-step with what `selectAllUnreadCount` filters on. See
        // `HomebaseFile.sqlUserDateMs()` for the formula.
        val msgByConversation = HashMap<Uuid, Pair<id.homebase.api.client.drives.HomebaseFile, Long?>>(rows.size)
        for (row in rows) {
            val convoId = row.conversation.fileMetadata.appData.uniqueId ?: continue
            val msg = row.message ?: continue
            msgByConversation[convoId] = msg to row.msgUserDateMs
        }
        val selfId = ChatProtocol.ConversationWithYourselfId
        val selfRemoved = msgByConversation[selfId]?.first?.takeIf { it.isSoftDeleted() }

        val selfFallback = if (selfRemoved != null) lastActiveMessage(selfId) else null

        val current = _conversations.value
        val toUnarchive = ArrayList<Pair<Uuid, Instant>>()
        val updated = current.items.map { ui ->
            if (ui.id == selfId && selfRemoved != null && selfFallback != null) {
                return@map ui.withLastActiveMessage(selfFallback.first, selfFallback.second, domain, selfRemoved.sqlUserDateMs())
            }
            val newest = msgByConversation[ui.id] ?: return@map ui
            val (message, sentMs) = (if ((newest.second ?: 0) <= ui.shownUntilMs) newest
            else dbm.chatReadCount.selectLastMessage(c.getIdentityId(), ui.id, ui.shownUntilMs)) ?: return@map ui
            if (message == null) return@map ui
            val patched = mapper.applyLastMessage(ui, message, domain, sqlUserDateMs = sentMs)
            val archivedAt = patched.archivedAt
            if (archivedAt == null || !shouldAutoUnarchive(
                    state = patched.conversationState,
                    archivedAt = archivedAt,
                    lastMessageUserDate = sentMs
                        ?.let { Instant.fromEpochMilliseconds(it) }
                        ?: patched.latestMessageTimestamp,
                    lastMessageIsFromActiveUser = patched.newestMessage?.isMine == true,
                )
            ) return@map patched
            toUnarchive += ui.id to archivedAt
            patched.copy(conversationState = ConversationState.Active, archivedAt = null)
        }

        val shown = _conversations.updateAndGet {
            it.copy(
                items = withLoadedLastMessages(now = it.items, before = current.items, loaded = updated),
                enrichment = it.enrichment.copy(hasLastMessages = true),
            )
        }
        writeDuePreviews(current.items, shown.items)
        correctStoredPreviews(domain)

        for ((id, baseline) in toUnarchive) {
            if (!autoUnarchiveGate.markFired(id, baseline)) continue
            Logger.i("ConversationStream: auto-unarchiving $id — message arrived after it was archived")
            try {
                onUnarchiveConversation?.invoke(id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Never let one bad conversation file abort the enrichment pass.
                Logger.e(e) { "ConversationStream: failed to auto-unarchive $id: ${e.message}" }
            }
        }

        Logger.i(tag = "ConvListPerf") {
            "enrichWithLastMessages end-to-end=${Clock.System.now().toEpochMilliseconds() - startedAt}ms " +
                    "(query=${afterQuery - startedAt}ms map=${Clock.System.now().toEpochMilliseconds() - afterQuery}ms) " +
                    "messages=${msgByConversation.size}/${current.items.size}"
        }
    }

    /**
     * ENRICHMENT — patches unread counts from `ChatReadCount` onto the
     * in-memory list, AND mirrors any peer-device read advances carried in
     * the conversation file's `localAppData.lastReadTime` (already exposed
     * via [ConversationUiModel.lastRead]) into `ChatReadCount`.
     *
     * Cold-load steady state: one SELECT, no writes. When a peer device
     * advanced read state, this pass does SELECT → batch UPSERT → re-SELECT
     * so the unread counts reflect the just-mirrored values before they're
     * patched onto the model.
     *
     * Invoked from cold-load ([start]), the [BackendEvent.DriveEvent.Stopped]
     * handler when [hasDirtyUnread] is true, and the WebSocket-batch
     * handler when [hasDirtyUnread] is true at end of batch. Flips
     * `enrichment.hasUnreadCounts` (first call only; subsequent calls just
     * patch counts).
     *
     * Clears the dirty set at the top — anything dirtied while this call
     * is in flight remains for the next checkpoint.
     *
     * @param trigger short label naming the call site (e.g. "ColdLoad",
     *   "Stopped", "WebSocketBatch"). Surfaces in the `ConvListPerf` log so
     *   we can attribute frequency without a stack walk.
     *
     * Safe to defer, safe to skip, safe to retry.
     */
    // Serialized entry point: [enrichMutex] ensures the ColdLoad direct call (start()) and the
    // channel-driven reruns (init collector) never overlap — each is a full-DB read + mirror
    // write, and concurrent runs were the 47–131s pileup.
    suspend fun enrichAllConversationsWithUnreadCounts(trigger: String) =
        enrichMutex.withLock { enrichUnreadLocked(trigger) }

    private suspend fun enrichUnreadLocked(trigger: String) {
        val startedAt = Clock.System.now().toEpochMilliseconds()
        // Take ownership of the current dirty set as we begin work. New
        // bits set during this call's lifetime persist for the next
        // checkpoint — preferred over a lost-wakeup race.
        clearDirtyUnread()
        val c = credentialsManager.requireActiveCredentials()
        // Taken before the query: a read landing after it must keep its own count.
        val lastReadAtQuery = _conversations.value.items.associate { it.id to it.lastRead }
        var unread = dbm.chatReadCount.selectAllUnreadCount(c.getIdentityId(), c.domain)

        // Mirror: only consider conversations that appear in the unread
        // result set. A conversation missing from this result has zero
        // unread under the current stored value, which means the badge is
        // already correct on this device — no mirror needed even if the
        // file's lastReadTime is ahead. Self-corrects on next markAsRead.
        val toUpsert = mutableListOf<Pair<Uuid, UnixTimeUtc>>()
        for (row in unread) {
            val modelMs = lastReadAtQuery[row.conversationId]?.toEpochMilliseconds() ?: continue
            val storedMs = row.lastReadTime ?: 0L
            if (modelMs > storedMs) {
                toUpsert.add(row.conversationId to UnixTimeUtc(modelMs))
            }
        }
        val mirroredCount = toUpsert.size
        if (toUpsert.isNotEmpty()) {
            dbm.chatReadCount.bulkUpsertLastReadTimes(toUpsert)
            // Re-query so the unread counts we apply reflect the mirror.
            unread = dbm.chatReadCount.selectAllUnreadCount(c.getIdentityId(), c.domain)
        }

        val left = _conversations.value.items.filter { it.exitedAt != null }.associateBy { it.id }
        val unreadMap = unread.associate { row ->
            row.conversationId to (left[row.conversationId]?.let { countUnread(it) } ?: row.unreadCount.toInt())
        }
        val mentionMap = if (_conversations.value.items.any { it.isGroup && unreadMap.containsKey(it.id) }) {
            unreadMentions.refresh(c.getIdentityId(), c.domain.domainName)
        } else {
            emptyMap()
        }

        var changed = 0
        val applied = _conversations.updateAndGet { current ->
            val items = applyUnreadCounts(current.items, lastReadAtQuery, unreadMap, mentionMap, trigger)
            changed = items.indices.count { items[it] !== current.items[it] }
            current.copy(
                items = items,
                enrichment = current.enrichment.copy(hasUnreadCounts = true),
            )
        }
        // Rows that arrived or whose lastRead moved mid-recount kept their old count, and a peer
        // read among them was never mirrored: count again rather than rely on the dirty set.
        if (applied.items.any { lastReadAtQuery[it.id] != it.lastRead }) {
            requestUnreadEnrichment("RecountRaced")
        }

        Logger.i(tag = "ConvListPerf") {
            "enrichAllConversationsWithUnreadCounts=${Clock.System.now().toEpochMilliseconds() - startedAt}ms " +
                    "trigger=$trigger mirrored=$mirroredCount changedRows=$changed totalRows=${applied.items.size}"
        }
    }

    /**
     * The list-level counterpart of [ConversationUiModel.advancedLastRead]:
     * runs that same entity transition on the in-memory entry for
     * [conversationId] (move lastRead + set dirty, together) and commits the
     * result back into the live list, re-deriving unreadCount from ChatReadCount
     * in the same state emission. Same name as the entity method on purpose —
     * the entity decides the next value, this applies it to the list. No-op if
     * the conversation isn't in memory yet or [candidate] isn't a genuine
     * advance.
     */
    override suspend fun advancedLastRead(conversationId: Uuid, candidate: Instant) {
        val convo = getConversationById(conversationId) ?: run {
            Logger.w(tag = "MarkAsRead") {
                "ConversationStream.advancedLastRead: convo=$conversationId NOT FOUND " +
                        "in in-memory list — UI badge will not update"
            }
            return
        }

        // The entity's single advance transition decides + moves lastRead +
        // sets dirty. If it's not a genuine advance, bail before the unread
        // query.
        if (convo.advancedLastRead(candidate) === convo) return

        val newCount = countUnread(convo)

        updateConversation(conversationId) { current ->
            val advanced = current.advancedLastRead(candidate)
            // Layer the freshly-computed unread on top of the advance (lastRead
            // + dirty). `unreadCount` needs the DB so the model can't own it.
            if (advanced === current) current else advanced.withUnreadCount(newCount)
        }
    }

    override suspend fun refreshUnreadCount(conversationId: Uuid) {
        val before = getConversationById(conversationId) ?: return
        val newCount = countUnread(before)
        updateConversation(conversationId) {
            val unchanged = it.lastRead == before.lastRead &&
                it.latestMessageTimestamp == before.latestMessageTimestamp
            if (unchanged) it.withUnreadCount(newCount) else it
        }
    }

    private suspend fun countUnread(conversation: ConversationUiModel): Int {
        val c = credentialsManager.requireActiveCredentials()
        return dbm.chatReadCount
            .selectUnreadCountForConversation(c.getIdentityId(), conversation.id, c.domain, conversation.shownUntilMs)
            .toInt()
    }

    // endregion

    // Full conversation list load from local DB.  One-shot — subsequent calls
    // return immediately.  This is what allows the AppModule preload at
    // onPostAuthenticated (the ~800ms cold-boot win) to coexist with
    // unconditional start() calls from the various ViewModels' init blocks
    // without re-running the whole load + enrichment pipeline.
    // Intended call sites — all user-initiated or startup:
    //   - AppModule onPostAuthenticated  (auth startup, preloads while UI composes)
    //   - ConversationListViewModel init (user navigates to list)
    //   - ArchivedConversationsViewModel init (user opens archived screen)
    //   - GroupSettingsViewModel init     (user opens group settings)
    // Do NOT call from DriveEvent.Stopped or other sync events — see init block above.

    /**
     * Clear all in-memory state so a subsequent [start] loads cleanly for
     * a different identity. Called from [onPostAuthenticated] before [start].
     */
    fun reset() {
        started = false
        // Loaded anew in a session whose first load is ready, the list has nothing to wait for.
        openedAfterFirstLoad = firstLoad.value is FirstLoad.Ready
        initialLoad.reset()
        _conversations.value = ConversationsData(dataReady = false)
        _shareableConversations.value = emptyList()
        deletedIds.clear()
        askedToClear.value = emptySet()
        statusScanDone = false
        groupChangesScanDone = false
        lastChatSyncStop = null
    }

    fun start() {
        if (started) return
        started = true
        Logger.d("ConversationStream: start() — loading full conversation list from DB")
        initialLoad.seed(optionalDriveActivation.syncState(chatLabeledDrive))
        scope.launch { runInitialLoad(atStart = true) }

        // Reactively update share cache when conversations, contacts or the share apps switched on change,
        // so the iOS share extension always has resolved display names.
        // Only launch once — subsequent start() calls reuse the existing collector.
        if (shareCacheJob == null) {
            shareCacheJob = scope.launch {
                @OptIn(kotlinx.coroutines.FlowPreview::class)
                combine(
                    _conversations,
                    contactService.contacts,
                    shareCacheWriter.activatedDestinations,
                    ::ShareCacheInputs,
                )
                    .debounce(500) // Avoid rapid writes during initial load
                    .collect { inputs ->
                        if (inputs.convos.dataReady) {
                            updateShareCache(inputs)
                        }
                    }
            }
        }
    }

    internal suspend fun runInitialLoad(atStart: Boolean) {
        runGuardedInitialLoad(onFailure = ::failInitialLoad) {
            // MANDATORY — flips dataReady=true for the UI once rows or a finished sync exist.
            loadBasicConversations(atStart)

            // ENRICHMENT — two passes run sequentially. Both go through
            // the single-threaded DB dispatcher anyway, so there's no benefit
            // to parallelism and sequencing keeps the log trace readable.
            // Ordering is deliberate: last-messages first (also drives the sort),
            // then unread counts.
            enrichWithLastMessages()
            enrichAllConversationsWithUnreadCounts(trigger = "ColdLoad")
        }
    }

    private suspend fun openAfterFirstLoad(ready: FirstLoad.Ready) {
        // Open from the start: its rows came with the messages the device had, and keep them.
        val hadRows = openedAfterFirstLoad
        // A sync that wrote the list and still runs brings the messages: until it has, a row mustn't say it has none.
        reloadAfterSync(recount = true, lastMessages = { hadRows || !ready.listWritten || lastChatSyncStop != null }) {
            // Its sync goes on to the messages: the list is whole without them.
            if (ready.listWritten) {
                initialLoad.rowsLanded()
                initialLoad.syncRoundFinished(completed = true)
            }
            loadNames()
            do {
                val stop = lastChatSyncStop
                groupChanges.takeInSynced(isAll = stop?.gotToItsEnd == true)
                // A sync that stopped meanwhile left its reload to this: once more, for that one.
            } while (!openingLock.withLock { (lastChatSyncStop === stop).also { if (it) openedAfterFirstLoad = true } })
        }
    }

    // The list's view model takes the contacts as they are when the rows show, and their own reload after the sync may
    // still be on its way. Never holds the list back.
    private suspend fun loadNames() = try {
        contactService.reload()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(e) { "ConversationStream: the contacts couldn't be read before the list opened: ${e.message}" }
    }

    /**
     * What a sync of Chat's brought. [takeIn] comes first, with the chat group changes: whoever left while we were offline
     * must not get our next message.
     */
    private suspend fun reloadAfterSync(recount: Boolean, lastMessages: () -> Boolean = { true }, takeIn: suspend () -> Unit) =
        runGuardedInitialLoad(onFailure = ::failInitialLoad) {
            takeIn()
            // The load drops what the two passes after it put on the rows, so neither may be left out for good.
            loadBasicConversations()
            // Asked after the load: a sync that stops meanwhile reloads for itself, and this load would undo its part.
            if (lastMessages()) enrichWithLastMessages()
            if (recount) requestUnreadEnrichment("DriveSyncStopped")
        }

    fun retryInitialLoad() {
        if (!started) return
        _conversations.update(initialLoad::retry)
        scope.launch { runInitialLoad(atStart = false) }
    }

    private fun noteChatSyncRound(result: BackendEvent.DriveResult, reloadFollows: Boolean) {
        // A paused round says nothing about the first sync: it stays pending, not failed.
        if (reloadFollows) initialLoad.rowsLanded()
        if (result !is BackendEvent.DriveResult.Cancelled) initialLoad.syncRoundFinished(result is BackendEvent.DriveResult.Completed)
        if (!reloadFollows) _conversations.update(initialLoad::settle)
    }

    private fun failInitialLoad() {
        initialLoad.loadFailed()
        _conversations.update(initialLoad::settle)
    }

    override fun getConversationById(conversationId: Uuid): ConversationUiModel? {
        return _conversations.value.items.firstOrNull { it.id == conversationId }
    }

    override fun momentsSeenUpToFlow(conversationId: Uuid): Flow<Instant?> =
        _conversations.map { data -> data.items.firstOrNull { it.id == conversationId }?.momentsSeenUpTo }.distinctUntilChanged()

    // region lastRead dirty tracking — the in-memory list is the source of
    // truth; the entity (ConversationUiModel) owns the transitions (dirty is
    // set by advancedLastRead, applied to the list by [advancedLastRead] above),
    // this class only reads the flag and clears it after a push.
    override fun getDirtyConversationIds(): List<Uuid> =
        _conversations.value.items.filter { it.dirty || it.previewDue }.map { it.id }

    override suspend fun clearLastReadDirtyIfUnchanged(conversationId: Uuid, pushed: UnixTimeUtc) {
        updateConversation(conversationId) { it.clearedDirtyIfUnchanged(pushed.milliseconds) }
    }

    override fun setPreviewDue(conversationId: Uuid, isDue: Boolean) = updateConversation(conversationId) { it.copy(previewDue = isDue) }

    /** Replace one conversation in the list via [transform] and emit. No-op if
     *  the conversation isn't present or [transform] returns an unchanged model. */
    private fun updateConversation(
        conversationId: Uuid,
        transform: (ConversationUiModel) -> ConversationUiModel,
    ) {
        _conversations.update { current ->
            val index = current.items.indexOfFirst { it.id == conversationId }
            if (index < 0) return@update current
            val updated = transform(current.items[index])
            if (updated == current.items[index]) current
            else current.copy(items = current.items.toMutableList().apply { this[index] = updated })
        }
    }
    // endregion

    fun onConversationLeft(conversationId: Uuid) {
        _conversations.value = _conversations.value.copy(
            items = _conversations.value.items.map { convo ->
                if (convo.id == conversationId)
                    convo.copy(conversationState = ConversationState.Left)
                else convo
            }
        )
    }

    /**
     * Drop the conversation from the in-memory list immediately. Called from the
     * conversation-delete UI flow so the row disappears as soon as the service-side
     * delete is enqueued, instead of lingering as a "deleted conversation" placeholder
     * (the result of [ConversationMapper.mapDeletedConversation] firing on the soft-
     * deleted file) until the next app start.
     *
     * Also records the id in [deletedIds] so [loadBasicConversations] keeps it out
     * of the list across subsequent reloads; without this the row would be
     * resurrected by the next DB read because the file is still on disk (soft-
     * deleted) until the outbox processes the server-side delete.
     */
    fun onConversationDeleted(conversationId: Uuid) {
        deletedIds += conversationId
        _conversations.value = _conversations.value.copy(
            items = _conversations.value.items.filterNot { it.id == conversationId }
        )
    }

    override suspend fun getRecipients(
        conversationId: Uuid,
        additionalRecipients: List<OdinId>,
        recipientOverride: List<OdinId>?,
    ): List<OdinId> {

        val domain = credentialsManager.requireActiveDomain()
        fun compute(): List<OdinId>? {
            val base = recipientOverride
                ?: getConversationById(conversationId)?.participants
                ?: return null
            return (base + additionalRecipients).filter { it != domain }.distinct()
        }

        val first = compute()
        if (recipientOverride == null &&
            conversationId != ChatProtocol.ConversationWithYourselfId &&
            first.isNullOrEmpty()
        ) {
            // The in-memory row may be a placeholder/Invalid map (participants=[]) or
            // missing entirely (e.g. an archived 1:1 opened via Contacts) while the DB
            // conversation file maps fine — re-map it into memory and try once more (#934).
            loadConversation(conversationId)
            return compute() ?: emptyList()
        }
        return first ?: emptyList()
    }

    private class ShareCacheInputs(
        val convos: ConversationsData,
        val contacts: List<id.homebase.core.contacts.ContactUiModel>,
        val destinations: List<ShareDestination>,
    )

    private suspend fun updateShareCache(inputs: ShareCacheInputs) {
        val conversations = inputs.convos.items
        val contacts = inputs.contacts
        try {
            val activeDomain = credentialsManager.getActiveDomain() ?: return
            val domain = activeDomain.domainName
            val contactMap = contacts.associateBy { it.odinId }

            val shareable = conversations.map { convo ->
                val otherParticipant = convo.participants
                    .firstOrNull { it != activeDomain }

                val avatarUrl = if (!convo.isGroupConversation && otherParticipant != null) {
                    otherParticipant.publicImageUrl()
                } else null

                // Resolve contact name using the same contact map pattern as ConversationEnricher
                val displayName = if (!convo.isGroupConversation && otherParticipant != null) {
                    contactMap[otherParticipant]?.name ?: convo.getDisplayName()
                } else {
                    convo.getDisplayName()
                }

                ShareableConversation(
                    id = convo.id.toString(),
                    displayName = displayName,
                    avatarInitials = convo.avatarInitials,
                    isGroup = convo.isGroupConversation,
                    participantCount = convo.participants.size,
                    lastMessageTimestamp = convo.latestMessageTimestamp.toEpochMilliseconds(),
                    avatarUrl = avatarUrl,
                )
            }
            _shareableConversations.value = shareable
            shareCacheWriter.updateCache(
                shareable,
                domain,
                inputs.destinations,
                ownerDisplayName = ownerSessionRepository.user.value?.ownName,
            )

            // Pre-cache group avatar images for the iOS share extension
            for (convo in conversations) {
                if (convo.avatarModel.type == ConversationAvatarModel.Type.ConversationImage) {
                    val imageData = convo.avatarModel.imageData ?: continue
                    try {
                        val cached = imageLoader.loadThumbnail(imageData, ImageSize.THUMB_SMALL)
                        if (cached != null) {
                            cacheStorage.writeGroupAvatar(convo.id.toString(), cached.bytes)
                        }
                    } catch (e: Exception) {
                        Logger.d(tag = "ConversationStream") {
                            "Failed to cache group avatar for ${convo.id}: ${e.message}"
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Logger.e(tag = "ConversationStream") { "Failed to update share cache: ${e.message}" }
        }
    }
}

private fun sumUnread(data: ConversationsData): Int = data.items.sumOf { it.unreadCount }

data class ConversationsData(
    val dataReady: Boolean = true,
    val items: List<ConversationUiModel> = emptyList(),
    val enrichment: EnrichmentState = EnrichmentState(),
    val initialSyncFailed: Boolean = false,
    /** A sync of Chat's has completed and [items] has what it brought; [ConversationStream.syncCompleted] comes before the rows. */
    val hasSyncedRows: Boolean = false,
)

/**
 * Tracks which optional enrichment passes have completed for the current
 * conversation list.
 *
 * All flags start `false`. The UI must be able to render with any
 * combination — a basic-only emit (all flags false) is legal and expected
 * on cold start. Each enrichment pass in [ConversationStream] flips its
 * own flag when its data has been merged into the list.
 *
 * Flags never go back to false for a given [ConversationsData] instance;
 * a new basic load (e.g. after logout / re-auth) replaces the whole value
 * with a fresh default [EnrichmentState].
 */
data class EnrichmentState(
    /** `true` once [ConversationStream.enrichWithLastMessages] has patched
     *  `newestMessage` + reordered by latest timestamp. */
    val hasLastMessages: Boolean = false,
    /** `true` once [ConversationStream.enrichAllConversationsWithUnreadCounts] has applied
     *  the unread counts from ChatReadCount. */
    val hasUnreadCounts: Boolean = false,
)

internal suspend fun runGuardedInitialLoad(onFailure: () -> Unit, load: suspend () -> Unit) {
    try {
        load()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(e) { "ConversationStream: initial load FAILED: ${e.message}" }
        onFailure()
    }
}

/** [held]: while it says so, nothing shows that didn't already. */
internal class InitialLoadGate(private val held: () -> Boolean = { false }) {
    private enum class Sync { Pending, Done, Failed }

    @Volatile
    private var sync = Sync.Pending

    @Volatile
    private var loadDone = false

    @Volatile
    private var hasSyncedRows = false

    @Volatile
    private var roundsRead = 0

    private val _roundsWithRows = MutableStateFlow(0)

    /** Taken before a load's query, for [loaded]: rows that land while it runs may not be in it. */
    val roundsWithRows: Int get() = _roundsWithRows.value

    // Never by seed: a round that was cut off leaves its drive Completed too.
    private val _syncCompleted = MutableStateFlow(false)
    val syncCompleted: StateFlow<Boolean> = _syncCompleted.asStateFlow()

    fun loaded(items: List<ConversationUiModel>, wasReady: Boolean, roundsRead: Int = roundsWithRows): ConversationsData {
        this.roundsRead = maxOf(this.roundsRead, roundsRead)
        noteSyncedRows()
        val ready = wasReady || (!held() && (items.isNotEmpty() || sync != Sync.Pending))
        val data = ConversationsData(
            dataReady = ready,
            items = items,
            initialSyncFailed = ready && items.isEmpty() && sync == Sync.Failed,
            hasSyncedRows = hasSyncedRows,
        )
        loadDone = true
        return data
    }

    fun seed(driveState: DriveState?) {
        if (sync != Sync.Pending) return
        when (driveState) {
            is DriveState.Completed -> sync = Sync.Done
            is DriveState.Failed -> sync = Sync.Failed
            else -> Unit
        }
    }

    fun rowsLanded() = _roundsWithRows.update { it + 1 }

    private fun noteSyncedRows() {
        if (_syncCompleted.value && roundsRead == roundsWithRows) hasSyncedRows = true
    }

    fun syncRoundFinished(completed: Boolean) {
        sync = if (completed || sync == Sync.Done) Sync.Done else Sync.Failed
        if (completed) {
            _syncCompleted.value = true
            noteSyncedRows()
        }
    }

    fun loadFailed() {
        if (sync != Sync.Done) sync = Sync.Failed
        loadDone = true
    }

    fun settle(current: ConversationsData): ConversationsData {
        if (held() || !loadDone || sync == Sync.Pending) return current
        return current.copy(
            dataReady = true,
            initialSyncFailed = current.items.isEmpty() && sync == Sync.Failed,
            hasSyncedRows = hasSyncedRows,
        )
    }

    fun retry(current: ConversationsData): ConversationsData {
        sync = Sync.Pending
        return if (current.items.isEmpty()) current.copy(dataReady = false, initialSyncFailed = false) else current
    }

    fun reset() {
        sync = Sync.Pending
        loadDone = false
        hasSyncedRows = false
        roundsRead = 0
        _roundsWithRows.value = 0
        _syncCompleted.value = false
    }
}
