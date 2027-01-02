package id.homebase.chat.services

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileStateFilter
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.drives.query.TimeRowCursor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.client.withRetry
import id.homebase.api.common.BatchResult
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.QueryBatch
import id.homebase.api.sync.database.ScannedMessage
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.groodle.GroodleVote
import id.homebase.chat.poll.PollVote
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.convo.UnreadMentionIndex
import id.homebase.core.contacts.ContactService
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.core.config.chatTargetDrive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

class ChatMessageStream(
    private val credentialsManager: CredentialsManager,
    private val contactService: ContactService,
    // Your name, or null when it is only your Homebase ID: OwnerSession.ownName.
    private val ownerDisplayName: () -> String?,
    private val dbm: DatabaseManager,
    private val eventBus: EventBus,
    private val scope: CoroutineScope,
    private val driveFileProvider: DriveFileProvider,
    private val payloadReader: PayloadReader,
    private val optimisticWriter: OptimisticWriter,
    private val serverHistory: ChatServerHistory,
    // Where conversation loads run and headers are mapped; tests pass their own dispatcher to stay in virtual time.
    private val mapDispatcher: CoroutineDispatcher = Dispatchers.Default,
    // Wired in DI, not resolved here: ChatMessageActionService -> MessageLookup -> ChatMessageStream is a cycle.
    private val pinMessage: suspend (messageId: Uuid, dependencyUniqueId: Uuid?) -> Unit = { _, _ -> },
    surfacedListeners: List<SurfacedListener> = emptyList(),
) : MessageLookup {
    // Test seam: the Stopped refresh runs on a real dispatcher, so advanceUntilIdle() is no barrier for it.
    internal var onPostSyncRefreshComplete: () -> Unit = {}

    // Cheap in-session dedup: messages whose auto-pin candidacy was already decided
    // this session, so an unrelated re-emit (reaction toggle, edit, delivery-status)
    // doesn't re-run shouldAutoPin. Cleared on logout. This is NOT the guard against
    // resurrecting a dismissed pin — that is the durable, synced
    // ChatProtocol.AutoPinDismissedTag, which (unlike this per-session set) also holds
    // across a restart and across the user's other devices. Auto-pin now runs on every
    // path that surfaces messages — loadConversation, processIncrementalBatch, and
    // refreshCachedWindows (DriveEvent.Stopped) — because that durable tag makes it safe.
    private val autoPinHandled = mutableSetOf<Uuid>()

    private val surfacedListeners: List<SurfacedListener> =
        listOf(SurfacedListener(::autoPinNewTypedMessages)) + surfacedListeners

    private val paginatedState = PaginatedConversationState()
    private val chatDrive = chatTargetDrive.alias

    // Per-conversation pinned-messages bar state (newest-first). Recomputed off the
    // same signals that refresh message windows: loadConversation, processIncrementalBatch
    // (covers both peer arrivals and own optimistic pin/unpin writes, which emit
    // BatchReceived) and DriveEvent.Stopped (silent cross-device sync). Keyed by
    // conversationId; only conversations the user has opened ever get an entry.
    private val _pinnedMessages = MutableStateFlow<Map<Uuid, List<MessageUiModel>>>(emptyMap())

    // Messages for open conversations are loaded on demand via loadConversation().
    // Two paths converge on paginatedState afterward:
    //   1) Live WS pushes arrive as DataEvent.BatchReceived → processIncrementalBatch.
    //   2) Silent DriveSync (no per-batch BatchReceived) finishes with
    //      DriveEvent.Stopped(totalCount > 0) → refreshCachedWindows.
    //      Gated on totalCount > 0 only — NOT on result == Success — because
    //      Stopped(Aborted, totalCount > 0) still means earlier batches'
    //      writes landed cleanly. Mirrors ConversationStream's post-Stopped
    //      reload.
    init {
        scope.launch {
            eventBus.events.collect { event ->
                when (event) {
                    // Logout: drop cached message windows for the previous identity.
                    is BackendEvent.SessionEnded -> {
                        paginatedState.reset()
                        _pinnedMessages.value = emptyMap()
                        autoPinHandled.clear()
                    }
                    is BackendEvent.OutboxEvent.OptimisticRollback -> {
                        if (event.driveId == chatDrive) {
                            paginatedState.removeMessage(event.uniqueId)
                        }
                    }

                    // The outbox permanently gave up on this item (permanent failure
                    // or 20 retries exhausted). For a message that means it will never
                    // arrive back from the server to clear isPendingSendTag — so the
                    // bubble would spin forever. Swap the pending tag for the failed
                    // tag so the bubble shows the error icon. Conversation/admin file
                    // drops are ignored in markSendFailed (no bubble).
                    is BackendEvent.OutboxEvent.OutboxItemDropped -> {
                        if (event.driveId == chatDrive) {
                            scope.launch { markSendFailed(event.uniqueId) }
                        }
                    }

                    // Upload succeeded — clear isPendingSendTag now instead of
                    // waiting for the server echo, which the open window can miss
                    // (#1120). See markSendSucceeded.
                    is BackendEvent.OutboxEvent.ItemCompleted -> {
                        if (event.driveId == chatDrive) {
                            scope.launch { markSendSucceeded(event.uniqueId) }
                        }
                    }

                    is BackendEvent.DriveEvent.Stopped -> {
                        if (event.driveId != chatDrive) return@collect
                        Logger.d("ChatMessageStream: Stopped(totalCount=${event.totalCount}, result=${event.result})")
                        // Silent-DriveSync contract: the chat-drive DriveSync just
                        // landed N files in DriveMainIndex with no per-batch
                        // BatchReceived emits.
                        //
                        // Gate on totalCount > 0 ALONE (not on result == Success):
                        // DriveSync.performSync increments totalCount per batch,
                        // and earlier batches' DB writes have already completed
                        // by the time a later batch fails. So a Stopped(Aborted)
                        // with totalCount > 0 still means real rows landed in
                        // DriveMainIndex — we want to surface those rather than
                        // wait for the next round (which on PermissionDenied may
                        // never come). totalCount == 0 means cursor at HEAD: no
                        // DB change, nothing to refresh.
                        if (event.totalCount > 0) {
                            scope.launch { refreshCachedWindows() }
                        }
                    }

                    is BackendEvent.DataEvent.BatchReceived -> {
                        if (event.driveId != chatDrive) return@collect
                        // Every BatchReceived is a live WS-push event (DriveSync is
                        // silent). The window gate inside processIncrementalBatch
                        // no-ops batches for conversations the user hasn't opened.
                        processIncrementalBatch(event.batchData)
                    }

                    // Started / Progress are state-machine signals we don't act on.
                    else -> {}
                }
            }
        }
    }

    // ---------- PUBLIC API ----------

    /** The window of a chat and where the chat starts, read again for each window and each change of the database. */
    fun observeMessages(conversationId: Uuid): StateFlow<ChatMessagesData> = flow {
        var startsAt = Instant.DISTANT_PAST
        val windows = paginatedState.windows.map { it[conversationId] ?: MessageWindow() }.distinctUntilChanged()
        combine(windows, merge(databaseChanges(conversationId), flowOf(Unit))) { window, _ -> window }
            .collect { window ->
                try {
                    startsAt = firstActiveSentAt(conversationId).toInstant()
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    Logger.w(throwable = e, tag = "ChatPaging") { "Couldn't read where $conversationId starts" }
                }
                emit(ChatMessagesData.Messages(window, startsAt))
            }
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), ChatMessagesData.Initializing)

    /** The chat database may have changed for [conversationId]: a batch touching it, a finished sync, an upload ending. */
    fun databaseChanges(conversationId: Uuid): Flow<Unit> = eventBus.events
        .filter { event ->
            when (event) {
                is BackendEvent.DataEvent.BatchReceived -> event.touches(conversationId)
                is BackendEvent.DriveEvent.Stopped -> event.driveId == chatDrive && event.totalCount > 0
                is BackendEvent.OutboxEvent.ItemCompleted -> event.driveId == chatDrive
                is BackendEvent.OutboxEvent.OutboxItemDropped -> event.driveId == chatDrive
                else -> false
            }
        }
        .map { }

    /** When the oldest message of [conversationId] that isn't deleted was sent: what is before that doesn't show. */
    private suspend fun firstActiveSentAt(conversationId: Uuid): UnixTimeUtc {
        val identityId = credentialsManager.requireActiveCredentials().getIdentityId()
        return UnixTimeUtc(dbm.chatReadCount.selectFirstActiveMessageSentAt(identityId, chatDrive, conversationId) ?: Long.MAX_VALUE)
    }

    /** What is worth reading: nothing from before the chat starts, nor what it isn't filled down to yet. */
    private suspend fun showsFrom(conversationId: Uuid, filledFrom: TimeRowCursor?) =
        TimeRowCursor.startOf(maxOf(firstActiveSentAt(conversationId), filledFrom?.time ?: UnixTimeUtc.ZeroTime))

    /** A batch touching [conversationId]: one pushed live, or my own optimistic write. */
    fun conversationBatches(conversationId: Uuid): Flow<Unit> = eventBus.events
        .filter { it is BackendEvent.DataEvent.BatchReceived && it.touches(conversationId) }
        .map { }

    /** [messageId] may have changed: a batch holding it, or a finished sync, which emits none. */
    fun messageChanges(messageId: Uuid): Flow<Unit> = eventBus.events
        .filter { event ->
            when (event) {
                is BackendEvent.DataEvent.BatchReceived -> event.driveId == chatDrive &&
                    event.batchData.any { it.fileMetadata.appData.uniqueId == messageId }
                is BackendEvent.DriveEvent.Stopped -> event.driveId == chatDrive
                else -> false
            }
        }
        .map { }

    private fun BackendEvent.DataEvent.BatchReceived.touches(conversationId: Uuid) =
        driveId == chatDrive && batchData.any { it.fileMetadata.appData.groupId == conversationId }

    fun hasCachedMessages(conversationId: Uuid): Boolean =
        paginatedState.hasCachedMessages(conversationId)

    /**
     * Reactive pinned-messages bar for [conversationId] (newest-first). Updates
     * whenever a pin/unpin lands (own optimistic write or cross-device sync) for
     * an open conversation. Empty until [loadConversation] runs.
     */
    fun observePinnedMessages(conversationId: Uuid): StateFlow<List<MessageUiModel>> =
        _pinnedMessages
            .map { it[conversationId].orEmpty() }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** One-shot read of the pinned messages for [conversationId] (newest-first). */
    suspend fun getPinnedMessages(conversationId: Uuid): List<MessageUiModel> {
        val c = credentialsManager.requireActiveCredentials()
        val jsonHeaders = dbm.driveLocalTagIndex.selectJsonHeadersByLocalTagInGroup(
            identityId = c.getIdentityId(),
            driveId = chatDrive,
            tagId = ChatProtocol.MessagePinnedTag,
            groupId = conversationId,
        )
        return withContext(mapDispatcher) {
            jsonHeaders.mapNotNull { json ->
                val header = runCatching {
                    OdinSystemSerializer.deserialize<HomebaseFile>(json)
                }.getOrNull() ?: return@mapNotNull null
                mapToMessageData(header, credentialsManager, ::resolveDisplayName)
            }
        }
    }

    /** Recompute and publish the pinned bar for one conversation. */
    private suspend fun refreshPinnedFor(conversationId: Uuid) {
        val pinned = getPinnedMessages(conversationId)
        _pinnedMessages.update { it + (conversationId to pinned) }
    }

    // Full message load from local DB for a single conversation.
    // Called when the user opens a conversation (ConversationListViewModel.selectConversation).
    // After a sync only when the window can't take what came: it replaces it.
    //
    // Loads the latest [PaginatedConversationState.PAGE_SIZE] messages and stores
    // them as a window with hasOlderMessages = result.hasMoreRows. Older messages
    // are paged in via loadOlderMessages when the user scrolls near the top.
    // The caller is the main thread mid pane transition, where every resume waits a frame: resume it once.
    suspend fun loadConversation(conversationId: Uuid): Unit = withContext(mapDispatcher) {
        val start = TimeSource.Monotonic.markNow()
        Logger.d("ChatMessageStream: loadConversation($conversationId)")
        // Register the load before reading: until setInitialWindow runs there is no
        // window, and both reconcilers skip windowless conversations — so a write
        // committing inside the fetch would be invisible to the fetch's SQLite
        // snapshot AND dropped by them, leaving a stale window cached forever (#1135).
        paginatedState.beginInitialLoad(conversationId)
        val racedConcurrentWrite = try {
            val filledFrom = serverHistory.filledFrom(conversationId)
            val result = fetchWindowPage(conversationId, filledFrom)
            val elapsed = start.elapsedNow()
            Logger.d("ChatMessageStream: loadConversation($conversationId) → ${result.records.size} messages in $elapsed (hasMore=${result.hasMoreRows})")
            paginatedState.setInitialWindow(
                conversationId = conversationId,
                messages = result.records,
                olderCursor = result.cursor,
                hasOlderMessages = result.hasMoreRows,
                filledFrom = filledFrom,
            )
            paginatedState.endInitialLoad(conversationId)
        } catch (t: Throwable) {
            // Without this a thrown fetch leaves the conversation permanently
            // "loading", so every later reconciler flags it and no one clears it.
            paginatedState.endInitialLoad(conversationId)
            throw t
        }
        if (racedConcurrentWrite) {
            // Exactly one re-read: the window now exists, so anything landing from
            // here on is picked up by the reconcilers. Looping until quiet would
            // never terminate under sustained sync traffic.
            //
            // merge = true because the re-read has its own snapshot boundary: a batch
            // upserted into the (now existing) window while this fetch runs is absent
            // from its results, and a replacing write would drop it permanently.
            val filledFrom = serverHistory.filledFrom(conversationId)
            val fresh = fetchWindowPage(conversationId, filledFrom)
            Logger.d("ChatMessageStream: loadConversation($conversationId) raced a concurrent write → re-read ${fresh.records.size} messages (hasMore=${fresh.hasMoreRows})")
            paginatedState.setInitialWindow(
                conversationId = conversationId,
                messages = fresh.records,
                olderCursor = fresh.cursor,
                hasOlderMessages = fresh.hasMoreRows,
                filledFrom = filledFrom,
                merge = true,
            )
        }

        // Cold open: evaluate auto-pin so a message confirmed while the app was closed
        // still pins, and populate the pinned bar — mirrors loadConversationAroundMessage.
        // Read the finalized window so a merged raced write is included; runs on both the
        // raced and common paths. Dismissed messages carry AutoPinDismissedTag and are skipped.
        val windowMessages = paginatedState.getWindow(conversationId)?.messages ?: return@withContext
        surface(conversationId, windowMessages)
    }

    /** What [messages] coming into an open chat set off, such as the auto-pin, and then the pinned bar. */
    private suspend fun surface(conversationId: Uuid, messages: List<MessageUiModel>) {
        surfacedListeners.runAll(messages)
        refreshPinnedFor(conversationId)
    }

    /**
     * Extend the loaded window with the next page of OLDER messages, using
     * [MessageWindow.olderCursor] as the boundary. No-op if the window
     * isn't loaded, no older page is available, or a previous load is still
     * in flight.
     */
    suspend fun loadOlderMessages(conversationId: Uuid) {
        val window = paginatedState.getWindow(conversationId) ?: run {
            Logger.d(tag = "ChatPaging") { "loadOlder($conversationId) skip: no window" }
            return
        }
        if (window.isLoadingOlder || !window.hasOlderMessages) {
            Logger.d(tag = "ChatPaging") {
                "loadOlder($conversationId) skip: isLoadingOlder=${window.isLoadingOlder} hasOlder=${window.hasOlderMessages}"
            }
            return
        }
        val sizeBefore = window.messages.size
        paginatedState.setLoadingOlder(conversationId, true)
        try {
            val start = TimeSource.Monotonic.markNow()
            val filledFrom = serverHistory.filledFrom(conversationId)
            if (reloadIfCutOff(conversationId, filledFrom)) return
            val result = fetchWindowPage(conversationId, filledFrom, window.olderCursor)
            if (!joins(conversationId, window) { it.olderCursor }) {
                paginatedState.setLoadingOlder(conversationId, false)
                return
            }
            // BEFORE the prepend: the last page would show the Header for one frame if the window still said it goes to the start.
            paginatedState.setFilledFrom(conversationId, filledFrom)
            paginatedState.prependOlderMessages(
                conversationId = conversationId,
                olderMessages = result.records,
                olderCursor = result.cursor,
                hasMore = result.hasMoreRows,
            )
            val after = paginatedState.getWindow(conversationId)
            Logger.d(tag = "ChatPaging") {
                "loadOlder($conversationId) +${result.records.size} hasMore=${result.hasMoreRows} " +
                    "windowSize=$sizeBefore→${after?.messages?.size} " +
                    "hasNewer=${after?.hasNewerMessages} took=${start.elapsedNow()}"
            }
        } catch (t: Throwable) {
            paginatedState.setLoadingOlder(conversationId, false)
            throw t
        }
    }

    /**
     * A fresh sync since this window was loaded may have left a gap above some of its messages, so nothing joins on to it any
     * more: it is loaded again, from the newest. True when it was.
     */
    private suspend fun reloadIfCutOff(conversationId: Uuid, filledFrom: TimeRowCursor?): Boolean {
        val isCutOff = messagesInWindow(conversationId).any { it.isBefore(filledFrom) }
        if (isCutOff) loadConversation(conversationId)
        return isCutOff
    }

    /** A chat cleared while it was scrolled far up shows nothing, not even what is new: it is loaded again, from the newest. True when it was. */
    suspend fun reloadIfNothingShows(conversationId: Uuid, messages: ChatMessagesData.Messages): Boolean {
        if (!messages.window.hasNewerMessages || messages.shown.isNotEmpty()) return false
        return try {
            loadConversation(conversationId)
            true
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Logger.w(throwable = e, tag = "ChatPaging") { "Couldn't load $conversationId from its newest" }
            false
        }
    }

    /** Whether the chat still has [window] at that [end]: a jump, or a trim, in the meantime put another in its place. */
    private fun joins(conversationId: Uuid, window: MessageWindow, end: (MessageWindow) -> QueryBatchCursor?): Boolean =
        paginatedState.getWindow(conversationId)?.let { end(it) == end(window) } == true

    /**
     * Fill the window of a chat just opened to a full page from the server, when this device has less. A load that failed when
     * the chat was open before may be tried again.
     */
    suspend fun fillWindow(conversationId: Uuid) {
        paginatedState.forgetOlderFromServerFailure(conversationId)
        while (true) {
            val window = paginatedState.getWindow(conversationId) ?: return
            if (window.messages.size >= PaginatedConversationState.PAGE_SIZE || !window.canLoadOlderFromServer) return
            loadOlderMessagesFromServer(conversationId)
        }
    }

    /**
     * Local history is exhausted but the server may hold older messages — fetch one server page, upsert it locally
     * (drive cursor untouched), then re-read through the normal local paging path so [MessageWindow.olderCursor] and
     * [MessageWindow.hasOlderMessages] advance atomically and local auto-paging resumes. A failure is thrown, and stays in
     * [MessageWindow.olderFromServerFailure].
     */
    suspend fun loadOlderMessagesFromServer(conversationId: Uuid) {
        val window = paginatedState.getWindow(conversationId) ?: run {
            Logger.d(tag = "ChatPaging") { "loadOlderFromServer($conversationId) skip: no window" }
            return
        }
        if (!window.canLoadOlderFromServer) {
            Logger.d(tag = "ChatPaging") {
                "loadOlderFromServer($conversationId) skip: loading=${window.isLoadingOlderFromServer} " +
                    "hasLocalOlder=${window.hasOlderMessages} serverHasMore=${window.serverHasMoreOlder}"
            }
            return
        }
        paginatedState.startLoadingOlderFromServer(conversationId)
        val added = try {
            val start = TimeSource.Monotonic.markNow()
            val anchor = window.messages.firstOrNull()?.sqlUserDate?.toEpochMilliseconds()
            val askedFrom = serverHistory.fetchOlderPage(conversationId, anchor)
            // Not the page's own: a fresh sync in between may have moved it.
            val filledFrom = serverHistory.filledFrom(conversationId)
            if (reloadIfCutOff(conversationId, filledFrom)) return
            val result = fetchPageJustSaved(conversationId, filledFrom, window, askedFrom)
            // For a window with nothing read into it yet, the page is the newest there is.
            val joins = joins(conversationId, window) { it.olderCursor } ||
                window.hasReadNothing && paginatedState.getWindow(conversationId)?.hasNewerMessages == false
            if (joins) {
                paginatedState.prependOlderMessages(
                    conversationId = conversationId,
                    olderMessages = result.records,
                    olderCursor = result.cursor,
                    hasMore = result.hasMoreRows,
                )
                // AFTER the prepend: flipping serverHasMoreOlder=false first would swap the
                // top row spinner → Header for one frame, and the Header's disappearance on the
                // insertion emission defeats both LazyColumn key anchoring and the prepend
                // compensation in ConversationContent (which keys off a marker row being
                // first-visible).
                paginatedState.olderPageFromServerLanded(conversationId, filledFrom)
            } else {
                paginatedState.endLoadingOlderFromServer(conversationId, failure = null)
            }
            Logger.i(tag = "ChatPaging") {
                "loadOlderFromServer($conversationId) localPage=${result.records.size} localHasMore=${result.hasMoreRows} " +
                    "filledFrom=$filledFrom took=${start.elapsedNow()}"
            }
            val shown = window.messages.mapTo(HashSet()) { it.id }
            if (joins) result.records.filterNot { it.id in shown } else emptyList()
        } catch (t: Throwable) {
            // Leaving the chat cancels it, which is no failure; its HTTP client closing is.
            paginatedState.endLoadingOlderFromServer(conversationId, failure = t.loadFailure().takeIf { currentCoroutineContext().isActive })
            throw t
        }
        if (added.isEmpty()) return
        withContext(mapDispatcher) {
            // A chat's first messages are news to this device; scrolling up through old ones mustn't pin each old poll.
            if (window.messages.size < PaginatedConversationState.PAGE_SIZE) surface(conversationId, added) else refreshPinnedFor(conversationId)
        }
    }

    /**
     * Extend the loaded window with the next page of NEWER messages, using
     * [MessageWindow.newerCursor] as the boundary. No-op if the window
     * isn't loaded, no newer page is available, or a previous load is still
     * in flight.
     */
    suspend fun loadNewerMessages(conversationId: Uuid) {
        val window = paginatedState.getWindow(conversationId) ?: run {
            Logger.d(tag = "ChatPaging") { "loadNewer($conversationId) skip: no window" }
            return
        }
        if (window.isLoadingNewer || !window.hasNewerMessages) {
            Logger.d(tag = "ChatPaging") {
                "loadNewer($conversationId) skip: isLoadingNewer=${window.isLoadingNewer} hasNewer=${window.hasNewerMessages}"
            }
            return
        }
        val sizeBefore = window.messages.size
        paginatedState.setLoadingNewer(conversationId, true)
        try {
            val start = TimeSource.Monotonic.markNow()
            if (reloadIfCutOff(conversationId, serverHistory.filledFrom(conversationId))) return
            val result = fetchMessages(
                conversationId = conversationId,
                limit = PaginatedConversationState.PAGE_SIZE,
                cursor = window.newerCursor,
                sortOrder = QueryBatchSortOrder.OldestFirst,
            )
            if (!joins(conversationId, window) { it.newerCursor }) {
                paginatedState.setLoadingNewer(conversationId, false)
                return
            }
            paginatedState.appendNewerMessages(
                conversationId = conversationId,
                newerMessages = result.records,
                newerCursor = result.cursor,
                hasMore = result.hasMoreRows,
            )
            val after = paginatedState.getWindow(conversationId)
            Logger.d(tag = "ChatPaging") {
                "loadNewer($conversationId) +${result.records.size} hasMore=${result.hasMoreRows} " +
                    "windowSize=$sizeBefore→${after?.messages?.size} " +
                    "hasOlder=${after?.hasOlderMessages} took=${start.elapsedNow()}"
            }
        } catch (t: Throwable) {
            paginatedState.setLoadingNewer(conversationId, false)
            throw t
        }
    }

    suspend fun nextUnreadMention(conversationId: Uuid, afterUserDateMs: Long): ScannedMessage? {
        val c = credentialsManager.requireActiveCredentials()
        // Live arrivals bump the row's mention count without scanning, so the index can lag the badge.
        UnreadMentionIndex(dbm).scan(c.getIdentityId(), c.domain.domainName)
        return dbm.chatMentionIndex.selectOldestMentionAfter(c.getIdentityId(), conversationId, afterUserDateMs)
    }

    suspend fun countUnreadMentions(conversationId: Uuid, afterUserDateMs: Long): Int =
        dbm.chatMentionIndex.countMentionsAfter(
            credentialsManager.requireActiveCredentials().getIdentityId(), conversationId, afterUserDateMs,
        )

    /**
     * True when [messageId] is present in the cached in-memory window for
     * [conversationId]. Lets a jump-to-message caller decide whether it needs a
     * re-seeded (centered) window — see [showAround] and [fetchAround] — or can
     * reuse the existing one. Returns false when the conversation has no window
     * cached at all.
     */
    fun isMessageInWindow(conversationId: Uuid, messageId: Uuid): Boolean =
        messageInWindow(conversationId, messageId) != null

    /** [isMessageInWindow], and not hidden there for being from before the chat starts. */
    suspend fun isMessageShown(conversationId: Uuid, messageId: Uuid): Boolean =
        messageInWindow(conversationId, messageId)?.isBefore(showsFrom(conversationId, filledFrom = null)) == false

    /** [messageId] as held by the cached in-memory window, without a DB read. */
    fun messageInWindow(conversationId: Uuid, messageId: Uuid): MessageUiModel? =
        messagesInWindow(conversationId).firstOrNull { it.id == messageId }

    fun messagesInWindow(conversationId: Uuid): List<MessageUiModel> =
        window(conversationId)?.messages.orEmpty()

    internal fun window(conversationId: Uuid): MessageWindow? = paginatedState.getWindow(conversationId)

    /** Opens a chat where it was left, at [messageId], or at its newest messages when this device can't show that. */
    suspend fun loadConversationAroundMessage(conversationId: Uuid, messageId: Uuid): Unit = withContext(mapDispatcher) {
        if (!showAround(conversationId, messageId)) loadConversation(conversationId)
    }

    /**
     * Shows a page of messages centered on [messageId], when that and all that was sent after it are on this device. When not
     * it returns false, and the chat stays as it is.
     */
    suspend fun showAround(conversationId: Uuid, messageId: Uuid): Boolean = withContext(mapDispatcher) {
        val target = getMessage(messageId)?.takeIf { it.conversationId == conversationId } ?: return@withContext false
        val filledFrom = serverHistory.filledFrom(conversationId)
        if (target.isBefore(showsFrom(conversationId, filledFrom))) return@withContext false
        // Same read-then-register race as loadConversation, and this is the path a
        // scroll-anchored open takes.
        paginatedState.beginInitialLoad(conversationId)
        val racedConcurrentWrite = try {
            seedWindowAround(conversationId, messageId, target, filledFrom)
            paginatedState.endInitialLoad(conversationId)
        } catch (t: Throwable) {
            paginatedState.endInitialLoad(conversationId)
            throw t
        }
        if (racedConcurrentWrite) {
            seedWindowAround(conversationId, messageId, target, serverHistory.filledFrom(conversationId), merge = true)
        }
        true
    }

    /**
     * [showAround], once our server has said when [messageId] was sent, if it isn't here, and the chat is filled down to it.
     * Until then the chat stays as it is, also when that fails, which is thrown.
     */
    suspend fun fetchAround(conversationId: Uuid, messageId: Uuid): AroundMessage = withContext(mapDispatcher) {
        val target = (getMessageFile(messageId) ?: driveFileProvider.getFileHeaderByUid(chatDrive, messageId, identityNotFoundOnly = true))
            ?.takeIf { it.fileMetadata.appData.fileType == ChatProtocol.MessageFileType && it.fileMetadata.appData.groupId == conversationId }
            ?: return@withContext AroundMessage.NotHere
        val sentAtMs = target.sqlUserDateMs()
        val wasFilled = serverHistory.fillDownTo(conversationId, sentAtMs) { oldestSentAfter(conversationId, sentAtMs) }
        if (wasFilled) {
            try {
                serverHistory.fetchOlderPage(conversationId)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                Logger.w(throwable = e, tag = "ChatPaging") { "a page above $messageId in $conversationId failed" }
            }
        }
        when {
            // Another load may have brought it into the window, where someone is scrolling by now.
            isMessageShown(conversationId, messageId) || showAround(conversationId, messageId) -> AroundMessage.Shown
            wasFilled || target.isSoftDeleted() -> AroundMessage.NotHere
            else -> AroundMessage.NotSynced
        }
    }

    private suspend fun oldestSentAfter(conversationId: Uuid, sentAtMs: Long): Long? = fetchMessages(
        conversationId, limit = 1, cursor = QueryBatchCursor(paging = TimeRowCursor.endOf(UnixTimeUtc(sentAtMs))), sortOrder = QueryBatchSortOrder.OldestFirst,
    ).records.firstOrNull()?.sqlUserDate?.toEpochMilliseconds()

    /**
     * Build (or rebuild) a window centered on [target]. [merge] is set on the
     * raced re-seed so a write upserted into the window while this fetch runs
     * survives the write-back — see [PaginatedConversationState.setInitialWindow].
     */
    private suspend fun seedWindowAround(
        conversationId: Uuid,
        messageUniqueId: Uuid,
        target: MessageUiModel,
        filledFrom: TimeRowCursor?,
        merge: Boolean = false,
    ) {
        val start = TimeSource.Monotonic.markNow()
        val halfPage = PaginatedConversationState.PAGE_SIZE / 2
        val olderHalfCursor = QueryBatchCursor(
            paging = TimeRowCursor.startOf(UnixTimeUtc(target.userDate))
        )
        val olderHalf = fetchWindowPage(conversationId, filledFrom, olderHalfCursor, limit = halfPage)
        val newerHalfCursor = QueryBatchCursor(
            paging = TimeRowCursor.endOf(UnixTimeUtc(target.userDate))
        )
        val newerHalf = fetchMessages(
            conversationId = conversationId,
            limit = halfPage,
            cursor = newerHalfCursor,
            sortOrder = QueryBatchSortOrder.OldestFirst,
        )
        val combined = (olderHalf.records + listOf(target) + newerHalf.records)
            .distinctBy { it.id }
        paginatedState.setInitialWindow(
            conversationId = conversationId,
            messages = combined,
            olderCursor = olderHalf.cursor,
            hasOlderMessages = olderHalf.hasMoreRows,
            newerCursor = newerHalf.cursor,
            hasNewerMessages = newerHalf.hasMoreRows,
            filledFrom = filledFrom,
            merge = merge,
        )
        Logger.d(tag = "ChatPaging") {
            "loadAround($conversationId, $messageUniqueId) older=${olderHalf.records.size}+anchor+newer=${newerHalf.records.size} " +
                "windowSize=${combined.size} hasOlder=${olderHalf.hasMoreRows} hasNewer=${newerHalf.hasMoreRows} took=${start.elapsedNow()}"
        }
        // Evaluate auto-pin and populate the pinned bar on open — mirrors
        // loadConversation. Without the refresh, opening to a saved scroll anchor
        // (the common case) leaves the bar empty until a live BatchReceived arrives.
        // Runs on both the initial seed and the raced merge=true re-seed
        // (autoPinNewTypedMessages/refreshPinnedFor are idempotent).
        surface(conversationId, combined)
    }

    /**
     * Re-query every cached conversation window down to where it has shown all
     * there was, and upsert the results into [paginatedState]: whatever a sync
     * brought, nothing is missing in between. Called from the
     * [BackendEvent.DriveEvent.Stopped] handler — `DriveSync.performSync`
     * is silent (no `BatchReceived` events), so the in-memory windows
     * would otherwise stay stale across a sync round.
     *
     * Skips windows where the user has scrolled deep into history
     * (`hasNewerMessages == true`): those refresh when the user scrolls back
     * to the latest page (`loadNewerMessages` pulls the intervening pages).
     *
     * Uses [PaginatedConversationState.upsert], so the scroll position,
     * isLoading flags and cursors are preserved, unless more came than that
     * can take.
     */
    private suspend fun refreshCachedWindows() {
        try {
            // Conversations mid-initial-load have no window to walk yet; flag them so
            // loadConversation re-reads instead of caching its pre-write snapshot.
            paginatedState.markAllInitialLoadsDirty()
            for (conversationId in paginatedState.windows.value.keys) {
                val window = window(conversationId) ?: continue
                if (window.hasNewerMessages) {
                    Logger.d("ChatMessageStream: refreshCachedWindows skip convo=$conversationId (paged into history)")
                    continue
                }
                try {
                    val filledFrom = serverHistory.filledFrom(conversationId)
                    if (reloadIfCutOff(conversationId, filledFrom)) continue
                    val shownTo = if (window.hasOlderMessages) window.olderCursor?.paging?.let { TimeRowCursor.startOf(it.time) } else window.filledFrom
                    val readTo = if (shownTo == null || filledFrom != null && shownTo < filledFrom) filledFrom else shownTo
                    val result = fetchWindowPage(conversationId, readTo, limit = window.messages.size + PaginatedConversationState.MAX_WINDOW_SIZE)
                    if (window(conversationId)?.hasNewerMessages != false) continue
                    if (result.hasMoreRows) {
                        loadConversation(conversationId)
                        continue
                    }
                    if ((filledFrom != window.filledFrom || window.hasReadNothing) && !window.hasOlderMessages) {
                        lookForOlder(conversationId, window, filledFrom, readTo = result.cursor)
                    }
                    paginatedState.setFilledFrom(conversationId, filledFrom)
                    // Hidden and not read again: they would show with their text once an older message moves the start. Of [window]
                    // only, as the start is read after it: what came since isn't before that.
                    val showsFrom = showsFrom(conversationId, filledFrom = null)
                    paginatedState.removeByFileId(conversationId, window.messages.filter { it.isBefore(showsFrom) }.mapTo(HashSet()) { it.fileId })
                    paginatedState.upsert(conversationId, result.records)
                    // Auto-pin here too, not only on live BatchReceived: an own-send
                    // confirmed while the WS was down (offline / backgrounded) syncs in via
                    // silent DriveSync (this path), and must still pin. Safe against
                    // re-pinning a dismissed message because the gate is now the durable
                    // AutoPinDismissedTag, not the per-session in-memory set.
                    // The newest only: an old poll someone scrolled up to isn't news.
                    surface(conversationId, result.records.take(PaginatedConversationState.PAGE_SIZE))
                } catch (t: Throwable) {
                    Logger.e(t) { "ChatMessageStream: refreshCachedWindows convo=$conversationId failed: ${t.message}" }
                }
            }
        } finally {
            onPostSyncRefreshComplete()
        }
    }

    /** Asks this device again what is below [window], which had shown all of it: the chat is filled from another point now. */
    private suspend fun lookForOlder(conversationId: Uuid, window: MessageWindow, filledFrom: TimeRowCursor?, readTo: QueryBatchCursor) {
        val cursor = if (window.hasReadNothing) readTo else window.olderCursor
        val next = fetchWindowPage(conversationId, filledFrom, cursor, limit = 1)
        if (joins(conversationId, window) { it.olderCursor }) {
            paginatedState.setOlder(conversationId, cursor, hasOlderMessages = next.records.isNotEmpty() || next.hasMoreRows)
        }
    }

// ---------- EVENT HANDLING ----------

    private suspend fun processIncrementalBatch(files: List<HomebaseFile>) {
        val messages = withContext(mapDispatcher) {
            files
                .filter { it.fileMetadata.appData.fileType == ChatProtocol.MessageFileType }
                .mapNotNull { mapToMessageData(it, credentialsManager, ::resolveDisplayName) }
        }

        val grouped = messages.groupBy { it.conversationId }
        Logger.d("ChatMessageStream: processIncrementalBatch ${messages.size} messages across ${grouped.size} conversation(s)")
        grouped.forEach { (conversationId, msgs) ->
            // An initial load that is mid-fetch gets a window of its own, also in place of one
            // that is there now: flag it — otherwise this batch is lost to both this gate and
            // the loader's pre-write snapshot.
            paginatedState.markInitialLoadDirty(conversationId)
            val window = paginatedState.getWindow(conversationId) ?: return@forEach
            // Scrolling down, or going to the newest, reads what is new.
            if (window.hasNewerMessages) return@forEach
            paginatedState.removeByFileId(conversationId, msgs.filter { it.leavesNoTrace }.mapTo(HashSet()) { it.fileId })
            paginatedState.upsert(conversationId, msgs.filterNot { it.leavesNoTrace || window.leavesOut(it) })
        }

        surfacedListeners.runAll(messages)

        // Refresh the pinned bar for every affected OPEN conversation. Done off the
        // window gate above (which defers history-paged windows) because a pin/unpin
        // must surface in the bar regardless of the scroll window. Covers own
        // optimistic pin/unpin writes (they emit BatchReceived) and peer arrivals.
        for (conversationId in grouped.keys) {
            if (paginatedState.getWindow(conversationId) == null) continue
            refreshPinnedFor(conversationId)
        }
    }

    /** An edit or a reaction brought [message], and not all that was sent after it is here. */
    private fun MessageWindow.leavesOut(message: MessageUiModel): Boolean = message.isBefore(filledFrom) && messages.none { it.id == message.id }

    private fun MessageUiModel.isBefore(filledFrom: TimeRowCursor?): Boolean =
        filledFrom != null && sqlUserDate.toEpochMilliseconds() < filledFrom.time.milliseconds

    /**
     * Auto-pin (#887) typed messages — Poll/Event/Groodle, and live-location only
     * while its share is active. Called from every path that surfaces messages
     * (loadConversation, processIncrementalBatch, refreshCachedWindows), so a message
     * pins no matter how it reaches the client — a live WS push, a cold open, or a
     * silent DriveSync of a send made while offline/backgrounded (that closes the
     * gap where a WS-down confirm would otherwise never pin).
     *
     * A message is skipped when it is already pinned, or when it carries the durable,
     * synced [ChatProtocol.AutoPinDismissedTag] — the user unpinned it, and that tag
     * (unlike the per-session [autoPinHandled] set) stops any device, in any session,
     * from resurrecting the pin. [autoPinHandled] is only an in-session dedup.
     *
     * An own optimistic send (`isPendingSend`) is DEFERRED, not pinned inline: while
     * pending, the message file exists only under a temp id that the create rekeys to
     * the server id, and the create's echo replaces the optimistic row — a pin
     * enqueued during that window targets the dead temp fileId (server 400) and is
     * clobbered by the echo. Leaving it un-handled lets the confirmed sighting (real
     * server fileId, no pending tag) pin it cleanly. As a backstop for any other
     * stale-fileId path (e.g. a manual pin of a still-pending message), the tags
     * request carries the message uniqueId so
     * DriveOutboxUploader.updateLocalMetadataTags re-resolves the fileId at send time.
     */
    private suspend fun autoPinNewTypedMessages(messages: List<MessageUiModel>) {
        if (messages.isEmpty()) return
        val now = Clock.System.now().toEpochMilliseconds()
        for (msg in messages) {
            if (msg.isDeleted) continue
            if (msg.isPinned) {
                autoPinHandled.add(msg.id)
                continue
            }
            // User dismissed this candidate (durable, synced AutoPinDismissedTag) —
            // never resurrect it, on any device or after any restart.
            if (msg.isAutoPinDismissed) {
                autoPinHandled.add(msg.id)
                continue
            }
            // Defer a still-sending message (temp fileId / echo-clobber) — see KDoc.
            if (msg.isPendingSend) continue
            if (!autoPinHandled.add(msg.id)) continue

            if (!shouldAutoPin(msg.messageContent, msg.ownReactions, now)) continue

            try {
                pinMessage(msg.id, null)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Logger.e(t) { "ChatMessageStream: auto-pin failed for ${msg.id}: ${t.message}" }
            }
        }
    }

    override suspend fun getMessage(messageId: Uuid): MessageUiModel? {
        // Diagnostic (debug aid): getMessage returning null is invisible at the call site (e.g. a blank
        // Message Info screen with no id/times). Log the two null paths — DB row missing vs.
        // present-but-unmappable (with the fields that decide mapping) — so the cause is a single log
        // read, not guesswork. Only fires on the anomaly path, so no steady-state spam.
        val messageFile = getMessageFile(messageId)
        if (messageFile == null) {
            Logger.w(tag = "MsgLookup") { "getMessage: no DB row for uniqueId=$messageId" }
            return null
        }
        val mapped = mapToMessageData(messageFile, credentialsManager, ::resolveDisplayName)
        if (mapped == null) {
            val a = messageFile.fileMetadata.appData
            Logger.w(tag = "MsgLookup") {
                "getMessage: row found but mapped to null uniqueId=$messageId " +
                    "fileType=${a.fileType} dataType=${a.dataType} groupId=${a.groupId} appUid=${a.uniqueId}"
            }
        }
        return mapped
    }

    override suspend fun resolveForNotification(
        conversationId: Uuid,
        messageId: Uuid,
    ): MessageUiModel? {
        // Local first. On a fresh push the message often isn't synced yet (the push handler
        // builds the notification before DriveSync runs), so fall back to fetching just this
        // header from the server — asHomebaseFile() decrypts it with the shared secret, so it
        // maps through the exact same pipeline as a local header. Null on any miss/failure.
        getMessage(messageId)?.let { return it }
        val fetched = try {
            driveFileProvider.getFileHeaderByUid(chatDrive, messageId)
        } catch (e: Exception) {
            Logger.w(tag = "MsgLookup") {
                "resolveForNotification fetch failed msg=$messageId: ${e.message}"
            }
            return null
        } ?: return null
        return mapToMessageData(fetched, credentialsManager, ::resolveDisplayName)
    }

    override suspend fun getMessageFile(messageId: Uuid): HomebaseFile? {
        val c = credentialsManager.requireActiveCredentials()
        return dbm.driveMainIndex.selectHomebaseFileByUnique(
            c.getIdentityId(),
            chatDrive,
            messageId
        )
    }

    /**
     * An outbox item for [uniqueId] was permanently dropped. If it's a chat *message*,
     * swap its [ChatProtocol.isPendingSendTag] for [ChatProtocol.isFailedSendTag] so the
     * bubble shows the Failed icon instead of spinning forever.
     *
     * Non-message drops are ignored: a dropped conversation file
     * (`uniqueId == conversationId`) or admin file has no message bubble; its dependent
     * messages each surface their own outcome via this same handler when they drop.
     */
    private suspend fun markSendFailed(uniqueId: Uuid) {
        val file = getMessageFile(uniqueId) ?: return
        if (file.fileMetadata.appData.fileType != ChatProtocol.MessageFileType) return

        val existingTags = file.fileMetadata.localAppData?.tags.orEmpty()
        // Already terminal — nothing to do (avoids a redundant upsert/BatchReceived).
        if (ChatProtocol.isFailedSendTag in existingTags) return

        val newTags = existingTags
            .filterNot { it == ChatProtocol.isPendingSendTag } + ChatProtocol.isFailedSendTag
        optimisticWriter.updateLocalTags(chatDrive, uniqueId, newTags)
    }

    /**
     * An outbox item for [uniqueId] uploaded successfully — drop its
     * [ChatProtocol.isPendingSendTag] so the bubble flips from the pending clock to
     * the Sent tick. Relying on the server echo alone isn't enough: DriveSync applies
     * the echo silently, then the duplicate WS push is guard-rejected on equal
     * `modified` and emits no BatchReceived, so an open window keeps serving the stale
     * pending model until a cold reload (#1120).
     *
     * The `updated` bump is +1 ms, far below the server `modified`, so the echo still
     * passes the DriveMainIndex guard and replaces the row. Idempotent — a tag already
     * cleared gives null from [tagsForSendSuccess] and no-ops.
     */
    private suspend fun markSendSucceeded(uniqueId: Uuid) {
        val file = getMessageFile(uniqueId) ?: return
        if (file.fileMetadata.appData.fileType != ChatProtocol.MessageFileType) return

        val existingTags = file.fileMetadata.localAppData?.tags.orEmpty()
        val newTags = tagsForSendSuccess(existingTags) ?: return
        optimisticWriter.updateLocalTags(chatDrive, uniqueId, newTags)
    }

    /** Walk the open conversations' in-memory message lists for a model whose
     *  `id == messageId` and return its `fileId`. The hit rate is effectively
     *  100% for messageId-keyed actions invoked from a visible message
     *  (toggleReaction's optimistic path is fileId-keyed and bypasses this
     *  entirely; the remaining call sites — getReactions, deleteMessage's
     *  fall-through — operate on a message the user just interacted with).
     *
     *  The scan is over distinct *open* conversations only, which is one for
     *  the active conversation in steady state. Returns `null` (caller must
     *  fall through to DB) if the message isn't loaded — including the case
     *  where it exists on disk but its conversation hasn't been opened.
     */
    override fun findCachedFileId(messageId: Uuid): Uuid? {
        val open = paginatedState.windows.value
        for ((_, window) in open) {
            for (m in window.messages) {
                if (m.id == messageId) return m.fileId
            }
        }
        return null
    }

    /**
     * What a page our server was [askedFrom] added to [window]: what is older, what was sent in the same millisecond as its
     * oldest but saved here after that, and what belongs between its messages.
     */
    private suspend fun fetchPageJustSaved(
        conversationId: Uuid,
        filledFrom: TimeRowCursor?,
        window: MessageWindow,
        askedFrom: TimeRowCursor?,
    ): BatchResult<MessageUiModel> {
        val oldest = window.olderCursor?.paging?.time ?: return fetchWindowPage(conversationId, filledFrom)
        var from = maxOf(oldest, askedFrom?.time ?: UnixTimeUtc(Long.MAX_VALUE))
        if (window.hasNewerMessages) from = minOf(from, UnixTimeUtc(window.messages.last().sqlUserDate))
        val shown = window.messages.count { UnixTimeUtc(it.sqlUserDate) <= from }
        return fetchWindowPage(
            conversationId, filledFrom, QueryBatchCursor(paging = TimeRowCursor.endOf(from)), limit = PaginatedConversationState.PAGE_SIZE + shown,
        )
    }

    /** The next page of what a chat shows, newest first: none of the messages it isn't filled down to yet. */
    private suspend fun fetchWindowPage(
        conversationId: Uuid,
        filledFrom: TimeRowCursor?,
        cursor: QueryBatchCursor? = null,
        limit: Int = PaginatedConversationState.PAGE_SIZE,
    ): BatchResult<MessageUiModel> {
        return fetchMessages(conversationId, limit, (cursor ?: QueryBatchCursor()).copy(stop = showsFrom(conversationId, filledFrom)))
    }

    suspend fun fetchMessages(
        conversationId: Uuid,
        limit: Int = 1000,
        cursor: QueryBatchCursor? = null,
        sortOrder: QueryBatchSortOrder = QueryBatchSortOrder.NewestFirst,
        /**
         * Optional header-level dataType filter (e.g. [ChatProtocol.ChatLocationMessageDataType]).
         * When set, the SQL query returns only messages stamped with one of these
         * dataTypes — lets callers page a single message kind (locations, dice…)
         * straight from the index instead of scanning every message client-side.
         */
        datatypesAnyOf: List<Int>? = null,
    ): BatchResult<MessageUiModel> {

        val c = credentialsManager.requireActiveCredentials()
        val queryBatch = QueryBatch(c.getIdentityId())

        // Note-to-self skips soft-deleted rows at SQL: a "you deleted your own
        // message" tombstone has no value and dropping them at the index level
        // is the perf win this PR was after. Regular conversations keep
        // tombstones (chat convention — peer-deleted messages render as a
        // "Deleted File" placeholder via MessageMapper's deleted-file branch).
        val fileStateFilter =
            if (conversationId == ChatProtocol.ConversationWithYourselfId) FileStateFilter.Active
            else FileStateFilter.All

        val queryStart = TimeSource.Monotonic.markNow()
        val result =
            queryBatch.queryBatchAsync(
                dbm = dbm,
                driveId = chatDrive,
                noOfItems = limit,
                cursor = cursor,
                sortOrder = sortOrder,
                sortField = QueryBatchSortField.UserDate,
                fileSystemType = 0,
                fileState = fileStateFilter,
                filetypesAnyOf = listOf(ChatProtocol.MessageFileType),
                datatypesAnyOf = datatypesAnyOf,
                groupIdAnyOf = listOf(conversationId)
            )
        val queryElapsed = queryStart.elapsedNow()

        val mapStart = TimeSource.Monotonic.markNow()
        val records = withContext(mapDispatcher) {
            result.records.mapNotNull { header ->
                mapToMessageData(header, credentialsManager, ::resolveDisplayName)
            }
        }
        val mapElapsed = mapStart.elapsedNow()

        if (queryElapsed + mapElapsed > 200.milliseconds) {
            // dbQuery (queue-wait + SQL) and mapping are measured locally here, so both are
            // accurate. The queue-wait-vs-SQL split for THIS exact query is in the paired
            // SlowDbRead line that executeReadQuery emits — we deliberately no longer read
            // DatabaseManager.lastReadTiming, a single shared cell a concurrent read can
            // clobber (it produced a garbled queueWait here).
            Logger.w(tag = "SlowMessageFetch") {
                "conversationId=$conversationId " +
                        "rawRecords=${result.records.size} " +
                        "mappedRecords=${records.size} " +
                        "dbQuery=$queryElapsed " +
                        "mapping=$mapElapsed"
            }
        }

        return BatchResult(
            records = records,
            hasMoreRows = result.hasMoreRows,
            cursor = result.cursor
        )
    }

    suspend fun searchMessages(
        searchQuery: String,
        limit: Int = 1000,
        cursor: QueryBatchCursor? = null
    ): BatchResult<MessageUiModel> {

        val c = credentialsManager.requireActiveCredentials()
        val queryBatch = QueryBatch(c.getIdentityId())

        // TODO - inject searchQuery into actual db query
        val result =
            queryBatch.queryBatchAsync(
                dbm = dbm,
                driveId = chatDrive,
                noOfItems = limit,
                cursor = cursor,
                sortOrder = QueryBatchSortOrder.NewestFirst,
                sortField = QueryBatchSortField.UserDate,
                fileSystemType = 0,
                filetypesAnyOf = listOf(ChatProtocol.MessageFileType),
            )

        // TODO - remove simple content search filter when actual query does filtering
        return BatchResult(
            records = withContext(mapDispatcher) {
                result.records
                    .filter { matchesSearchQuery(it, searchQuery) }
                    .mapNotNull { mapToMessageData(it, credentialsManager, ::resolveDisplayName) }
            },
            hasMoreRows = result.hasMoreRows,
            cursor = result.cursor
        )
    }

    override suspend fun getMessages(
        messageIds: List<Uuid>,
        conversationId: Uuid,
    ): BatchResult<MessageUiModel> {

        // Empty input is a no-op — no need to round-trip the driver. Note this
        // also dodges the QueryBatch `uniqueIdAnyOf = emptyList()` shape that
        // would otherwise emit a `uniqueId IN ()` clause SQLite rejects.
        if (messageIds.isEmpty()) {
            return BatchResult(
                records = emptyList(),
                hasMoreRows = false,
                cursor = QueryBatchCursor(),
            )
        }

        val c = credentialsManager.requireActiveCredentials()
        val queryBatch = QueryBatch(c.getIdentityId())

        // Passing groupIdAnyOf alongside uniqueIdAnyOf makes the chat-shape
        // branch in QueryBatch (kt:262) fire, pinning idx_chatmessage_convid_userDate
        // via INDEXED BY — the lookup becomes a tight per-conversation seek
        // rather than the global CreatedDate scan the planner picks without
        // ANALYZE statistics. See MessageLookup.getMessages for context.
        val result =
            queryBatch.queryBatchAsync(
                dbm = dbm,
                driveId = chatDrive,
                noOfItems = messageIds.size,
                cursor = null,
                sortOrder = QueryBatchSortOrder.NewestFirst,
                sortField = QueryBatchSortField.UserDate,
                fileSystemType = 0,
                filetypesAnyOf = listOf(ChatProtocol.MessageFileType),
                groupIdAnyOf = listOf(conversationId),
                uniqueIdAnyOf = messageIds,
            )

        return BatchResult(
            records = withContext(mapDispatcher) {
                result.records.mapNotNull {
                    mapToMessageData(
                        it,
                        credentialsManager,
                        ::resolveDisplayName
                    )
                }
            },
            hasMoreRows = result.hasMoreRows,
            cursor = result.cursor
        )
    }

    override suspend fun loadFullMessage(conversationId: Uuid, messageId: Uuid): String? {

        val header = getMessage(messageId) ?: return null

        val descriptor = header.payloads?.firstOrNull { it.key == ChatProtocol.DefaultPayloadKey }

        if (descriptor == null) {
            return null
        }

        val payloadIv = (descriptor.iv ?: throw IllegalStateException(
                "encrypted payload requires key header"
            )).bytes

        val fullMessage = withRetry(tag = "ChatMessageStream") {


            val response = payloadReader.bytes(
                at = PayloadLocation.Own(chatDrive, header.fileId),
                key = descriptor.key,
                keyHeader = KeyHeader(
                    iv = payloadIv,
                    aesKey = header.keyHeader.aesKey
                )
            ) ?: return@withRetry null

            try {
                val payloadJson = response.bytes.decodeToString()
                val payload =
                    OdinSystemSerializer.deserialize<ChatMessagePayload>(payloadJson)

                payload.message
            } catch (t: Throwable) {
                Logger.e(t) { "Failed to deserialize payload for message $messageId" }
                null
            }
        } ?: return null


        // ---- update loaded conversation in memory ----

//        val current = conversationState.messages.value[conversationId] ?: return fullMessage
//
//        val updated =
//            current.map {
//                if (it.id == messageId) {
//                    it.copy(
//                        content = fullMessage,
//                        hasMore = false
//                    )
//                } else it
//            }
//
//        conversationState.set(conversationId, updated)

        return fullMessage
    }

    private suspend fun resolveDisplayName(odinId: OdinId): String =
        contactService.displayNameOf(odinId, credentialsManager.requireActiveDomain(), ownerDisplayName())

}

sealed interface ChatMessagesData {
    data object Initializing : ChatMessagesData

    data class Messages(val window: MessageWindow, val startsAt: Instant) : ChatMessagesData {
        /** The window can hold messages from before the chat starts, also as they were before they were deleted. */
        val shown: List<MessageUiModel> get() = window.messages.filterNot { it.isBeforeStart() }

        /** Whether this device has older messages that show. */
        val showsOlder: Boolean get() = window.hasOlderMessages && window.olderCursor?.paging?.let { startsAt <= it.time.toInstant() } != false

        fun hides(messageId: Uuid): Boolean = window.messages.any { it.id == messageId && it.isBeforeStart() }

        private fun MessageUiModel.isBeforeStart() = sqlUserDate < startsAt
    }
}

// A view-once caption is viewer-only; matching it would confirm the text without opening.
internal fun matchesSearchQuery(header: HomebaseFile, query: String): Boolean {
    val appData = header.fileMetadata.appData
    if (appData.dataType == ChatProtocol.ChatViewOnceMessageDataType) return false
    return appData.content?.contains(query, ignoreCase = true) == true
}

/**
 * Auto-pin decision for #887, extracted so the actionability guards are unit-testable.
 *
 * True only when a freshly-seen typed message is still actionable, so a re-delivery
 * via BatchReceived — a peer's reaction/edit, or a fresh device's first sighting — can
 * NOT resurrect a pin the user already dismissed by voting or by the event/share
 * ending. [ChatMessageStream.autoPinHandled] is per-device and in-memory, so it can't
 * carry that decision across devices or restarts; the durable signal is the message's
 * own state. A null (parse-failed) descriptor is left unpinned — we can neither preview
 * nor age it. [nowMs] is epoch-ms; [ownReactions] are the current user's decoded vote
 * codes (`_p0`, `_1Y`).
 */
internal fun shouldAutoPin(
    content: MessageContent?,
    ownReactions: List<String>,
    nowMs: Long,
): Boolean = when (content) {
    is MessageContent.Poll -> content.descriptor?.let {
        PollVote.ownVotes(ownReactions, it.options.size).isEmpty()
    } ?: false
    is MessageContent.Groodle -> content.descriptor?.let {
        GroodleVote.myVotes(ownReactions, it.slots.size, it.allowMaybe).isEmpty()
    } ?: false
    is MessageContent.Event -> content.descriptor?.let {
        nowMs <= (it.endUtcMs ?: (it.startUtcMs + 3_600_000L))
    } ?: false
    is MessageContent.Location -> {
        val until = content.descriptor?.liveShareUntilMs
        until != null && nowMs < until
    }
    else -> false
}
