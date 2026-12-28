package id.homebase.chat.services

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.files.ExportDestination
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.PayloadDownloadService
import id.homebase.api.client.drives.files.SendReadReceiptByFileIdsOutboxRequest
import id.homebase.api.client.drives.files.reactions.DriveFileGroupReactionProvider
import id.homebase.api.client.drives.files.reactions.ToggleReactionResult
import id.homebase.api.client.drives.files.reactions.ToggleReactionResultType
import id.homebase.api.client.drives.upload.FileIdFileIdentifier
import id.homebase.api.client.drives.upload.PayloadDeleteKey
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UpdateLocalMetadataTagsOutboxRequest
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.client.drives.files.DeleteLocalFilesByFileIdRequest
import id.homebase.api.sync.database.CancelOutcome
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.TombstoneRetention
import id.homebase.api.sync.database.enqueued
import id.homebase.chat.data.ConversationUiModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.api.client.drives.files.reactions.ReactionContent
import id.homebase.api.crypto.Md5
import id.homebase.chat.services.outbox.MutationOutcome
import id.homebase.chat.services.convo.ConversationLoader
import id.homebase.chat.services.convo.ConversationParticipantLookup
import id.homebase.chat.services.convo.ConversationService
import id.homebase.chat.services.convo.LocalLastReadUpdater
import id.homebase.core.clipboard.copyImageToClipboard
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.widget.EmojiReaction
import kotlin.uuid.Uuid

/** Server-enforced cap on reactions per user per message. The client mirrors
 *  the rule so we don't enqueue a request the server will reject with
 *  UnhandledScenario / "Too many Reactions". */
const val MAX_REACTIONS_PER_USER_PER_MESSAGE = 5

class ChatMessageActionService(
    private val conversationService: ConversationService,
    private val participantLookup: ConversationParticipantLookup,
    private val conversationLoader: ConversationLoader,
    private val localLastReadUpdater: LocalLastReadUpdater,
    private val messageLookup: MessageLookup,
    private val reactionProvider: DriveFileGroupReactionProvider,
    private val credentialsManager: CredentialsManager,
    private val payloadReader: PayloadReader,
    private val payloadDownloadService: PayloadDownloadService,
    private val dbm: DatabaseManager,
    private val outboxSync: OutboxSync,
    private val optimisticWriter: OptimisticWriter,
) {
    private val chatDrive = chatTargetDrive.alias


    /**
     * Mark a set of [messages] as read in [conversationId]. The caller (the
     * scroll-visibility watcher in `ConversationMessagesPane`, or the
     * per-message swipe) is the *only* place that triggers this — and at the
     * point it fires, those exact `MessageUiModel`s are already loaded in the
     * conversation's in-memory window. So we use them directly: no DB
     * round-trip to re-fetch what we just rendered. The model already carries
     * every field this function reads (`localReadTimestamp`, `isDeleted`,
     * `isPendingSend`, `fileId`, `userDate`, `isAuthoredBy(domain)`).
     *
     * The bulk "mark every message in the conversation" path is a different
     * action that routes to [markAllAsRead]; this function is only the
     * per-message variant.
     */
    suspend fun markAsReadByFiles(conversationId: Uuid, messages: List<MessageUiModel>) {

        // Empty list is a no-op — don't bother with the log spam or the
        // suppressed-advance arc below. Defensive: the visibility watcher
        // already filters out a pure-empty emit upstream, but a caller could
        // pass an empty list (e.g. all-self-authored visible set collapsed
        // before reaching here in a future caller), and we want a quiet exit.
        if (messages.isEmpty()) return

        Logger.d(tag = TAG) { "enter convo=$conversationId messages=${messages.size}" }

        val domain = credentialsManager.requireActiveDomain()

        val unreadRecords = messages
            .filter {
                it.localReadTimestamp == null &&
                        !it.isDeleted &&
                        !it.isPendingSend &&
                        !it.isAuthoredBy(domain)
            }

        Logger.d(tag = TAG) {
            val excluded = messages.size - unreadRecords.size
            "filter eligible=${unreadRecords.size} excluded=$excluded " +
                    "(excluded reasons: self-authored | already-read | deleted | pending-send)"
        }

        // Local lastReadTime should advance to cover any non-deleted, non-pending message
        // the user just viewed — even self-authored or already-receipted ones (e.g. Note-to-Self
        // has no peer-eligible messages, but the user has clearly "read up to here").
        val viewedRecords = messages.filter { !it.isDeleted && !it.isPendingSend }
        if (viewedRecords.isEmpty()) {
            Logger.d(tag = TAG) {
                "no viewed records — early return; convo=$conversationId no outbox row, no local advance"
            }
            return
        }

        // Advance no further than the newest message the user actually saw.
        // `MessageUiModel.userDate` is the *clamped* display value
        // (`min(appData.userDate, transitCreated)`) while selectAllUnreadCount
        // filters on the un-clamped DriveMainIndex.userDate — so read-bookkeeping
        // runs on `sqlUserDate`, which is that same SQL column. Using the clamped
        // value here is what stuck the badge at 1 for a message that had been read.
        //
        // The conversation's `latestMessageTimestamp` is deliberately NOT used as a
        // floor: it belongs to the newest message in the DB, which is not necessarily
        // one that ever reached the window. Marking that read (#1135) clears the badge
        // that is the only signal the tail is missing.
        val newReadTime = viewedRecords.maxOf { it.sqlUserDate }
        val convoLatest =
            participantLookup.getConversationById(conversationId)?.latestMessageTimestamp
        Logger.d(tag = TAG) {
            "newReadTime(ms)=${newReadTime.toEpochMilliseconds()} " +
                    "(clampedViewedMax=${
                        viewedRecords.maxOf { it.userDate }.toEpochMilliseconds()
                    } " +
                    "convoLatest=${convoLatest?.toEpochMilliseconds()} " +
                    "viewed=${viewedRecords.size} receipt-eligible=${unreadRecords.size})"
        }

        // Send a read receipt only if there are receipt-eligible records. For
        // Note-to-Self / all-self-authored views, we skip the outbox but still advance local state.
        val enqueued = if (unreadRecords.isNotEmpty()) {
            val fileIds = unreadRecords.map { it.fileId }
            val result = outboxSync.tryEnqueue(
                request = SendReadReceiptByFileIdsOutboxRequest(
                    driveId = chatDrive,
                    fileIds = fileIds,
                )
            )
            Logger.d(tag = TAG) {
                "enqueue receipt: result=$result drive=$chatDrive fileIdsCount=${fileIds.size}"
            }
            if (!result.enqueued) {
                Logger.w(tag = TAG) {
                    "outbox.tryEnqueue → $result — skipped DB upsert + enrich; convo=$conversationId"
                }
            }
            result.enqueued
        } else {
            Logger.d(tag = TAG) {
                "no receipt-eligible records — skipping outbox; advancing local read state only"
            }
            true
        }

        if (!enqueued) {
            return
        }

        // Hot-path short-circuit. The entity-owned gate
        // [ConversationUiModel.resolveLastReadAdvance] runs again inside
        // the setter, but checking here spares us a SQL upsert, the
        // appdata round-trip, and the COUNT-based enrich on every re-entry
        // into a fully-read conversation.
        val convo = participantLookup.getConversationById(conversationId)
        if (convo != null && convo.resolveLastReadAdvance(newReadTime) == null) {
            val staleUnread = convo.lastRead >= convo.latestMessageTimestamp &&
                (convo.unreadCount > 0 || convo.unreadMentionCount > 0)
            Logger.d(tag = TAG) {
                "convo=$conversationId resolveLastReadAdvance suppressed " +
                        "(currentMs=${convo.lastRead.toEpochMilliseconds()} " +
                        "latestMs=${convo.latestMessageTimestamp.toEpochMilliseconds()} " +
                        "newMs=${newReadTime.toEpochMilliseconds()}) — skipping upsert" +
                        if (staleUnread) "; recounting unread=${convo.unreadCount}" else " + enrich"
            }
            // lastRead is past every message yet the badge shows unread: repair the count, no upsert.
            if (staleUnread) participantLookup.refreshUnreadCount(conversationId)
            return
        }

        // The setter owns the only-increases rule, the ChatReadCount upsert,
        // the in-memory advance (lastRead + dirty + unreadCount), AND the
        // debounced outbox enqueue. The read-receipt send above is
        // fire-and-forget; local read state reflects what the user read
        // locally regardless of receipt delivery.
        localLastReadUpdater.updateLocalLastReadTime(
            conversationId,
            UnixTimeUtc(newReadTime)
        )
    }

    /**
     * Bulk "mark all as read" for an entire conversation. Advances local
     * lastReadTime to the conversation's latest message timestamp.
     *
     * Deliberately does NOT enqueue read receipts — receipts are an
     * "I actually read this" signal, and a bulk-dismiss action shouldn't
     * impersonate that. The advance still propagates to other devices via
     * `localLastReadUpdater.updateLocalLastReadTime` (which writes the
     * conversation file's localAppData and the outbox syncs that).
     *
     * No-op if the conversation isn't in memory or the database, or if its
     * lastRead is already at or past the latest message.
     */
    suspend fun markAllAsRead(conversationId: Uuid) {
        val convo = participantLookup.getConversationById(conversationId)
            ?: run {
                // Cold process (notification action): nothing is in memory yet.
                conversationLoader.loadConversation(conversationId)
                participantLookup.getConversationById(conversationId)
            }
            ?: return
        val newReadTime = convo.resolveLastReadAdvance(convo.latestMessageTimestamp) ?: return

        Logger.d(tag = TAG) {
            "markAllAsRead convo=$conversationId advancing to ms=${newReadTime.toEpochMilliseconds()}"
        }
        // The setter advances the in-memory model (lastRead + dirty + unread)
        // as well as persisting and scheduling the writeback.
        localLastReadUpdater.updateLocalLastReadTime(
            conversationId,
            UnixTimeUtc(newReadTime),
        )

        // Sanity check: after advancing lastRead to the conversation's latest
        // message timestamp, the unread count should be 0. If not, there's a
        // SQL/in-memory clock divergence — e.g. a message whose appData.userDate
        // is greater than what enrichWithLastMessages reported as latestMessage-
        // Timestamp (the in-memory mapper falls back to authorSpecificDate when
        // appData.userDate is null, which can drift from the SQL d.userDate
        // column). Logging it loudly so we can investigate.
        val after = participantLookup.getConversationById(conversationId)
        if (after != null && after.unreadCount > 0) {
            Logger.w(tag = TAG) {
                "markAllAsRead convo=$conversationId left unreadCount=${after.unreadCount} " +
                        "after advancing lastRead to latestMessageTimestamp(ms)=" +
                        "${newReadTime.toEpochMilliseconds()} — likely SQL/in-memory userDate divergence"
            }
        }
    }

    internal companion object {
        fun reactionSetRowKey(messageId: Uuid, scope: String): Uuid =
            Md5.toGuidId("reaction-set:$messageId:$scope")

        // Not the messageId: the reaction rows it waits for themselves wait for any row keyed by the messageId.
        fun viewOnceStripRowKey(messageId: Uuid): Uuid = Md5.toGuidId("viewonce-strip:$messageId")

        private const val TAG = "MarkAsRead"
        private const val REACTIONS_TAG = "ChatReactions"
    }

    suspend fun toggleReaction(conversationId: Uuid, messageId: Uuid, emoji: String):
            ToggleReactionResult {
        if (!isValidEmoji(emoji)) return ToggleReactionResult(
            resultType = ToggleReactionResultType.None
        )

        val reactionJson = OdinSystemSerializer.serialize(ReactionContent(emoji = emoji))

        // The writer's own point lookup supplies fileId — nothing here may scan the
        // drive (the old requireFileId QueryBatch cost ~500 ms ahead of the bubble update).
        val (resultType, _) = optimisticWriter.toggleReaction(chatDrive, messageId, reactionJson) {
            getRecipients(conversationId)
        }
        return ToggleReactionResult(resultType = resultType)
    }

    /**
     * Applies a vote-style reaction change (RSVP, Groodle slot, poll option) as one
     * idempotent set-state row: removes first, then adds. The row is keyed per
     * (message, scope) so a newer tap replaces a still-pending one.
     */
    suspend fun setReactions(
        conversationId: Uuid,
        messageId: Uuid,
        change: ReactionSetChange,
        runAfter: Uuid? = null,
    ): MutationOutcome {
        require(change.add.none { it in change.remove }) { "add and remove overlap" }
        if ((change.add + change.remove).any { !isValidEmoji(it) }) {
            return MutationOutcome.Refused(IllegalArgumentException("invalid reaction code"))
        }
        val toJson = { code: String -> OdinSystemSerializer.serialize(ReactionContent(emoji = code)) }
        val rowKey = reactionSetRowKey(messageId, change.scope)
        val outcome = optimisticWriter.setReactions(
            driveId = chatDrive,
            uniqueId = messageId,
            rowKey = rowKey,
            add = change.add.map(toJson).toSet(),
            remove = change.remove.map(toJson).toSet(),
            dependencyUniqueId = runAfter ?: messageId,
        ) { getRecipients(conversationId) }
        Logger.i(tag = REACTIONS_TAG) {
            "setReactions msg=$messageId scope=${change.scope} add=${change.add} remove=${change.remove} " +
                "rowKey=$rowKey outcome=$outcome"
        }
        return outcome
    }

    // -------------------- DELETE --------------------

    /**
     * [runAfter] is an outbox row key (see [reactionSetRowKey]) the server delete must wait for,
     * for a caller whose earlier queued write would otherwise race the delete and lose.
     * A create uploading right now is stopped. False when nothing was deleted: the message or its conversation is
     * gone, its create is checked out by no worker in this process, or the delete couldn't be queued.
     */
    suspend fun deleteMessage(
        messageId: Uuid,
        deleteForEveryone: Boolean,
        runAfter: Uuid? = null,
    ): Boolean {
        val msg = messageLookup.getMessage(messageId) ?: return false

        // What's queued for this message decides whether the server even knows
        // about it. A pending *create* (UploadNewFile) means it never reached the
        // server; a pending *edit* (UpdateFile) means it did. We can't use
        // msg.isPendingSend for this — an edit re-stamps isPendingSendTag, so a
        // sent-then-edited message looks "pending" yet still needs a server delete.
        // cancelPending also removes any queued *edit* here — its content is moot,
        // and leaving it would race the server delete enqueued below.
        when (val cancel = outboxSync.cancelPending(chatDrive, messageId)) {
            CancelOutcome.CancelledCreate -> {
                // Never reached the server: drop it locally. No server delete —
                // recipients never received it, and there is no remote file to
                // remove.
                return optimisticWriter.removeOptimisticFile(chatDrive, messageId)
            }

            is CancelOutcome.InFlight -> {
                if (cancel.isCreate) {
                    // Resolved before the stop: past it, only the enqueue can still fail.
                    val conversation = conversationService.getConversation(msg.conversationId) ?: return false
                    val everyone = deleteRecipients(conversation, deleteForEveryone = true)
                    val chosen = if (deleteForEveryone) everyone else null
                    // Once the upload is stopped, the message must go too, even if the screen closes meanwhile.
                    return withContext(NonCancellable) {
                        val stop = outboxSync.stopUpload(chatDrive, messageId)
                        if (stop is CancelOutcome.InFlight && stop.isCreate) {
                            Logger.w { "deleteMessage: create for $messageId is checked out by no worker here — delete refused" }
                            return@withContext false
                        }
                        // Never confirmed sent, so meant to reach no one even for a delete for me; otherwise the create
                        // finished before the stop and the user's choice holds.
                        val unsent = stop == CancelOutcome.Stopped || stop == CancelOutcome.CancelledCreate
                        deleteStoppedCreate(messageId, if (unsent) everyone else chosen, runAfter, unsent)
                    }
                }
                // An in-flight *edit* isn't stopped: the file
                // exists server-side, so the delete below is sound: it drains
                // after the edit and removes the file — the same end state the
                // old unconditional deleteBy produced (it never stopped a
                // running edit upload anyway).
            }

            CancelOutcome.Cancelled, CancelOutcome.NothingPending, CancelOutcome.Stopped -> Unit
        }

        val conversation = conversationService.getConversation(msg.conversationId) ?: return false
        val recipients = deleteRecipients(conversation, deleteForEveryone)

        // Soft-delete only for now (hardDelete = false) — propagates to other clients via sync.
        // Hard-delete will be added as a second phase (user invokes delete again on soft-deleted msg).
        return optimisticWriter.deleteFile(chatDrive, messageId, recipients, hardDelete = false, runAfter) == MutationOutcome.Queued
    }

    private suspend fun deleteRecipients(conversation: ConversationUiModel, deleteForEveryone: Boolean): List<OdinId>? {
        if (!deleteForEveryone) return null
        val domain = credentialsManager.requireActiveCredentials().domain
        return conversation.participants.filter { it != domain }
    }

    private suspend fun deleteStoppedCreate(messageId: Uuid, recipients: List<OdinId>?, runAfter: Uuid?, unsent: Boolean): Boolean {
        // The server may have taken the whole create before the stop, under a fileId we never learnt.
        val queued = outboxSync.tryEnqueue(
            DeleteLocalFilesByFileIdRequest(
                driveId = chatDrive,
                fileIds = emptyList(),
                uniqueIds = listOf(messageId),
                recipients = recipients,
            ),
            dependencyUniqueId = runAfter,
        )
        // An unsent message is removed either way, as it would never send nor go away; false says the server copy, if
        // the create landed, may stay. A sent one is only deleted locally behind a queued server delete.
        if (!queued.enqueued) Logger.e { "deleteMessage: server delete for stopped create $messageId not queued ($queued)" }
        val removed = (unsent && optimisticWriter.removeOptimisticFile(chatDrive, messageId)) ||
            (queued.enqueued && optimisticWriter.writeDeleteAlreadyQueued(chatDrive, messageId) == MutationOutcome.Queued)
        return removed && queued.enqueued
    }

    // An update, not a delete, so the server keeps the header's reactions and the `_vo` opened signal.
    suspend fun stripViewOnceMedia(messageId: Uuid, runAfter: Uuid? = null) {
        val identityId = credentialsManager.requireActiveCredentials().getIdentityId()
        val file = dbm.driveMainIndex.selectHomebaseFileByUnique(identityId, chatDrive, messageId) ?: return
        val metadata = file.fileMetadata
        val payloadKeys = metadata.payloads.orEmpty().map { it.key }
        if (file.isSoftDeleted() || payloadKeys.isEmpty()) return

        val appData = metadata.appData
        val keyHeader = file.keyHeader.withNewIv()
        val unencryptedMetadata = UploadFileMetadata(
            allowDistribution = false,
            isEncrypted = file.serverFileIsEncrypted,
            accessControlList = file.serverMetadata.accessControlList,
            versionTag = metadata.versionTag,
            appData = UploadAppFileMetaData(
                uniqueId = messageId,
                tags = appData.tags,
                groupId = appData.groupId,
                fileType = appData.fileType,
                dataType = appData.dataType,
                userDate = appData.userDate,
                archivalStatus = appData.archivalStatus,
                content = TombstoneRetention.viewOnceKindOnly(appData.content),
            ),
        )
        val request = buildResendUpdateRequest(
            driveId = chatDrive,
            messageId = messageId,
            keyHeader = keyHeader,
            unencryptedMetadata = unencryptedMetadata,
            recipients = emptyList(),
            payloads = emptyList(),
            toDeletePayloads = payloadKeys.map(::PayloadDeleteKey),
            thumbnails = emptyList(),
        )
        val enqueued = outboxSync.replaceEnqueue(
            request, priority = 1, dependencyUniqueId = runAfter, uniqueId = viewOnceStripRowKey(messageId),
        )
        check(enqueued.enqueued) { "view-once strip not queued (outbox: $enqueued)" }
        optimisticWriter.writeUpdate(chatDrive, keyHeader, unencryptedMetadata, payloadDescriptors = emptyList())
    }

    
    suspend fun getReactions(messageId: Uuid, knownFileId: Uuid? = null): List<EmojiReaction> {
        val fileId = knownFileId ?: requireFileId(messageId)
        val response = reactionProvider.listReactions(chatDrive, fileId)

        // Decode per row, not all-or-nothing: one malformed reactionContent used
        // to throw out of the map() and wipe the entire roster. Same guarded
        // decode the count path (PollVote.counts) already goes through.
        val decoded = response.reactions.mapNotNull { item ->
            val emoji = decodeReactionCode(item.reactionContent)
            if (emoji == null) {
                Logger.w(tag = REACTIONS_TAG) {
                    "getReactions: skipping undecodable reactionContent from ${item.odinId} on message=$messageId"
                }
                return@mapNotNull null
            }
            EmojiReaction(
                messageId = messageId,
                odinId = item.odinId,
                created = UnixTimeUtc(item.created),
                emoji = emoji,
            )
        }

        Logger.d(tag = REACTIONS_TAG) {
            "getReactions: message=$messageId fileId=$fileId rows=${response.reactions.size} decoded=${decoded.size}"
        }
        return decoded
    }

    suspend fun requireFileId(messageId: Uuid): Uuid {
        // In-memory tier first: if the message's conversation is currently
        // open and loaded, the MessageUiModel already carries fileId — no
        // DB round-trip needed. Hit rate is effectively 100% for the
        // remaining caller (getReactions on a visible message).
        messageLookup.findCachedFileId(messageId)?.let { return it }

        // Cache miss → indexed primary-key lookup.
        val credentials = credentialsManager.requireActiveCredentials()
        val file = dbm.driveMainIndex.selectHomebaseFileByUnique(
            credentials.getIdentityId(), chatDrive, messageId
        ) ?: throw Exception("invalid message id $messageId")
        return file.fileId
    }

    private fun isValidEmoji(input: String?): Boolean = !input.isNullOrBlank() && input.length <= 8

    private suspend fun getRecipients(conversationId: Uuid): List<OdinId> {
        val credentials = credentialsManager.requireActiveCredentials()
        val conversation = conversationService.requireConversation(conversationId)
        val recipients =
            conversation.participants.filterNot { odinId -> odinId == credentials.domain }
        return recipients
    }

    // -------------------- PIN / UNPIN --------------------
    //
    // Per-message pin state rides on localAppData.tags ([ChatProtocol.MessagePinnedTag]),
    // mirroring ConversationService.updateConversationTags but against a MESSAGE file:
    // optimistic local write first (so the bar updates immediately), then an
    // update-local-metadata-tags outbox row so the pin syncs to the user's other
    // devices. Never shared with peers.

    /**
     * Read-modify-write the message file's local tags. Writes the new tag set
     * optimistically (immediate UI), then — unless [localOnly] — enqueues an
     * update-local-metadata-tags outbox row carrying the full new tag list.
     *
     * [dependencyUniqueId]: order the tags update AFTER another pending row for
     * the same message. Critical for a just-sent message — its create
     * (UploadNewFile) is still queued and `localAppData.versionTag` is null until
     * the server confirms; running the tags update first would 404 (NotFound) and
     * the outbox would drop it. Passing the messageId chains it behind the create.
     */
    private suspend fun updateMessageTags(
        messageId: Uuid,
        dependencyUniqueId: Uuid? = null,
        localOnly: Boolean = false,
        transform: (Set<Uuid>) -> Set<Uuid>,
    ) {
        val credentials = credentialsManager.requireActiveCredentials()
        val file = dbm.driveMainIndex.selectHomebaseFileByUnique(
            credentials.getIdentityId(), chatDrive, messageId
        ) ?: return

        val currentTags = file.fileMetadata.localAppData?.tags?.toSet() ?: emptySet()
        val newTags = transform(currentTags)
        if (newTags == currentTags) return // idempotent — no write, no sync

        optimisticWriter.updateLocalTags(
            driveId = chatDrive,
            uniqueId = messageId,
            newTags = newTags.toList(),
        )
        if (localOnly) return

        // Random outbox uniqueId so this doesn't collide with a concurrent
        // UpdateFileByUniqueId row keyed by messageId (UNIQUE(driveId, uniqueId)
        // would otherwise silently drop one); dependencyUniqueId still orders it.
        outboxSync.tryEnqueue(
            request = UpdateLocalMetadataTagsOutboxRequest(
                file = FileIdFileIdentifier(
                    fileId = file.fileId.toString(),
                    targetDrive = chatTargetDrive,
                ),
                tags = newTags.map { it.toString() },
                // Stable id so the uploader targets the current (post-rekey) fileId —
                // a just-sent message's fileId here is a temp id that the create rekeys.
                uniqueId = messageId,
            ),
            driveId = chatDrive,
            uniqueId = Uuid.random(),
            dependencyUniqueId = dependencyUniqueId,
        )
    }

    /**
     * Pin a message. [manual] = true for a deliberate user pin from the menu: it sets
     * the durable [ChatProtocol.ManualPinnedTag] so the pin is **sticky** — the on-open
     * auto-expiry prune leaves it alone. Auto-pin passes false. Either way the pin
     * clears any prior [ChatProtocol.AutoPinDismissedTag] — an explicit pin overrides a
     * dismissal.
     */
    suspend fun pinMessage(
        messageId: Uuid,
        dependencyUniqueId: Uuid? = null,
        manual: Boolean = false,
    ) {
        updateMessageTags(messageId, dependencyUniqueId) { tags ->
            val pinned = tags + ChatProtocol.MessagePinnedTag - ChatProtocol.AutoPinDismissedTag
            if (manual) pinned + ChatProtocol.ManualPinnedTag else pinned
        }
    }

    /**
     * Remove the pin (and the sticky [ChatProtocol.ManualPinnedTag] if present).
     *
     * [dismiss] = true additionally sets the durable, synced
     * [ChatProtocol.AutoPinDismissedTag] so auto-pin never resurrects the message — for
     * a **user** dismissal (manual unpin). An auto-condition unpin (expired event,
     * answered poll) passes false: the message isn't user-dismissed and stays eligible
     * if the condition reverses (e.g. an un-answered poll).
     *
     * [localOnly] = true keeps the change on this device only (no outbox). Auto-expiry
     * pruning now syncs, so this defaults false; kept for any purely-local unpin.
     */
    suspend fun unpinMessage(
        messageId: Uuid,
        localOnly: Boolean = false,
        dismiss: Boolean = false
    ) {
        updateMessageTags(messageId, localOnly = localOnly) { tags ->
            val cleared = tags - ChatProtocol.MessagePinnedTag - ChatProtocol.ManualPinnedTag
            if (dismiss) cleared + ChatProtocol.AutoPinDismissedTag else cleared
        }
    }

    /** Hides a moment from my own stream; synced to my devices like a pin. */
    suspend fun hideMoment(messageId: Uuid) {
        updateMessageTags(messageId) { it + ChatProtocol.MomentHiddenTag }
    }

    suspend fun getPayloadBytes(
        fileId: Uuid, payloadKey: String, keyHeader: KeyHeader
    ): ByteArray? {
        val response = payloadReader.bytes(PayloadLocation.Own(chatTargetDrive.alias, fileId), payloadKey, keyHeader)
        return response?.bytes
    }

    /** Decrypts the image [payload] of [fileId] onto the system clipboard; false (logged) on failure. */
    suspend fun copyImagePayloadToClipboard(fileId: Uuid, payload: PayloadDescriptor, messageKeyHeader: KeyHeader): Boolean =
        try {
            val iv = payload.iv ?: error("payload not uploaded")
            val contentType = payload.contentType ?: error("payload has no content type")
            copyImageToClipboard {
                val bytes = getPayloadBytes(fileId, payload.key, KeyHeader(iv.bytes, messageKeyHeader.aesKey))
                    ?: error("payload not found")
                bytes to contentType
            }
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = "ChatMessageActionService") { "Failed to copy image: ${e.message}" }
            false
        }

    /** A chat payload as a file for another app, in `share_outbound/` ([PayloadDownloadService.exportPlayable]). */
    suspend fun exportToShareOutbound(
        fileId: Uuid, payload: PayloadDescriptor, keyHeader: KeyHeader, suffix: String
    ): String? = payloadDownloadService.exportPlayable(chatTargetDrive.alias, fileId, payload, keyHeader, ExportDestination.ShareOutbound(suffix))

    suspend fun exportToUploadTemp(
        fileId: Uuid, payload: PayloadDescriptor, keyHeader: KeyHeader, prefix: String, suffix: String
    ): String? = payloadDownloadService.exportPlayable(chatTargetDrive.alias, fileId, payload, keyHeader, ExportDestination.UploadTemp(prefix, suffix))
}
