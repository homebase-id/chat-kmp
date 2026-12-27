package id.homebase.chat.data

import androidx.compose.runtime.Immutable
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.chat.services.ChatProtocol
import id.homebase.core.avatars.ConversationAvatarModel
import kotlin.time.Instant
import kotlin.uuid.Uuid

@Immutable
data class ConversationUiModel(
    // TODO: Move the data objects / classes into Conversation.kt ?
    val id: Uuid,
    val name: String,
    val latestMessageTimestamp: Instant, // Timestamp of the last message in this convo
    val unreadCount: Int = 0,
    /** Unread messages that mention the signed-in identity; group conversations only. */
    val unreadMentionCount: Int = 0,
    val avatarInitials: String,
    val avatarTiny: EmbeddedThumb?,
    val participants: List<OdinId> = listOf(),
    val isPinned: Boolean = false,
    val copiesMomentsToPhotos: Boolean = true,
    val lastRead: Instant,
    /**
     * True when [lastRead] has advanced locally, or the file's preview is to
     * change ([withNewestMessage]), but that hasn't been
     * pushed to the server yet. The deferred lastRead writeback flush walks
     * the conversation list, pushes the dirty ones, and clears the flag.
     * Bookkeeping for the writeback — not rendered by the UI.
     */
    val dirty: Boolean = false,
    val avatarModel: ConversationAvatarModel,
    /** The newest message on this device. */
    val newestMessage: LastMessageHere? = null,
    /** What the conversation file has of its last message. */
    val storedPreview: LastMessagePreview? = null,
    val storedPreviewFix: StoredPreviewFix? = null,
    /** The chat has had a message, even if none is on this device. */
    val hasHadMessages: Boolean = false,
    /**
     * Unsent composer draft for this conversation (markdown), surfaced as a
     * "Draft:" preview in the list row when non-blank. Owner-private, synced
     * across the user's own devices; null when there is no draft. #1122.
     */
    val draft: String? = null,
    val momentsSeenUpTo: Instant? = null,
    val admins: Set<OdinId>,
    val conversationState: ConversationState = ConversationState.Active,
    val isGroup: Boolean = false,
    val isLegacyGroup: Boolean = false,
    val exitedAt: Instant? = null,
    /** Null unless archived, and on threads archived before the stamp existed. */
    val archivedAt: Instant? = null,
    /** Server-stamped last-modified time of the conversation file (fileMetadata.updated). */
    val fileUpdated: Instant = Instant.fromEpochMilliseconds(0),
    /**
     * Server-stamped creation time of the conversation file (fileMetadata.created).
     * Sync-independent, so it's the reliable "chatting since" date — unlike the
     * oldest *locally-synced* message. Epoch 0 when unknown (e.g. an orphan
     * placeholder created before its real header synced).
     */
    val fileCreated: Instant = Instant.fromEpochMilliseconds(0),
) {
    fun isCurrentUserAdmin(odinId: OdinId): Boolean {
        return admins.contains(odinId)
    }

    /**
     * Mandatory gate for any caller about to advance lastRead. Returns
     * [candidate] if the advance has semantic effect, or null when the
     * write should be suppressed. Two suppression reasons:
     *
     *   1. **Monotonic** — lastRead never regresses. The candidate must
     *      be strictly greater than the current [lastRead].
     *   2. **Saturated** — [lastRead] is already at or past every known
     *      message ([latestMessageTimestamp]). Advancing further has no
     *      semantic effect: unread count is already 0, and peer devices
     *      can't act on "even more read." The conv-file stamp + outbox
     *      push that would follow would be pure noise.
     *
     * Callers MUST go through this — do NOT compare [candidate] to
     * [lastRead] ad-hoc. Centralising the rule here is what keeps the
     * mark-as-read flows (per-message, mark-all-as-read, future callers)
     * from drifting.
     */
    fun resolveLastReadAdvance(candidate: Instant): Instant? = when {
        lastRead >= latestMessageTimestamp -> null  // saturated
        candidate <= lastRead -> null                // not advancing
        else -> candidate
    }

    /**
     * if [candidate] is a genuine lastRead advance
     * (per [resolveLastReadAdvance]), return this with `lastRead` moved up AND
     * `dirty` set — together, so the flag and the value it represents can never
     * drift. Otherwise, returns this unchanged. The entity owns the rule;
     * immutable, so it returns the next state rather than mutating, and the
     * list owner swaps it in. `unreadCount` is layered on by the caller (it
     * needs a DB query the model can't do).
     */
    fun advancedLastRead(candidate: Instant): ConversationUiModel =
        resolveLastReadAdvance(candidate)?.let { copy(lastRead = it, dirty = true) } ?: this

    /**
     * Clear the dirty flag when pushing an update to the server but only if
     * its current [lastRead] still equals [pushedMs] and [pushedPreview] is still
     * what the file should have (i.e. nothing advanced
     * while the writeback was in flight). If a newer advance landed, it stays
     * dirty so the newer value gets pushed next round. Compare-and-clear, expressed
     * on the entity so the "still at the pushed value?" rule lives with the data.
     */
    fun clearedDirtyIfUnchanged(pushedMs: Long, pushedPreview: LastMessagePreview?): ConversationUiModel =
        if (dirty && lastRead.toEpochMilliseconds() == pushedMs && previewToStore(pushedPreview) == pushedPreview) copy(dirty = false)
        else this

    /**
     * Reconcile this (local) model's [lastRead], [storedPreview] and [dirty] against
     * what a conversation file just received from the
     * network carries (a peer device's mark-as-read, or our own pushed advance echoing
     * back). [lastRead] never regresses — take the max. [dirty] (we still owe
     * the server a push) is kept ONLY while our local read still leads the
     * remote or its preview isn't what it should be; once the remote catches up the server already
     * has our position, so the flag is stale — clear it.
     */
    fun reconciledWithRemote(remoteLastRead: Instant, remotePreview: LastMessagePreview?): ConversationUiModel {
        val reconciled = copy(
            lastRead = maxOf(lastRead, remoteLastRead),
            storedPreview = remotePreview,
            storedPreviewFix = storedPreviewFix?.takeIf { it.at == remotePreview?.at && it.preview != remotePreview },
        )
        return reconciled.copy(dirty = dirty && (lastRead > remoteLastRead || reconciled.owesPreview))
    }

    /** The later of what this device has and what the file has; at the same time it is the same message, and this device's says more. */
    val lastMessageHere: LastMessageHere?
        get() = newestMessage?.takeIf { newest -> fileLastMessage.let { it == null || newest.at >= it.at } }

    /** What the row says, or null when that isn't known: no message here nor in the file, or of a kind this app doesn't know. */
    val lastMessage: LastMessagePreview?
        get() = lastMessageHere.let { if (it != null) it.preview else fileLastMessage }

    val lastMessageFrom: OdinId? get() = lastMessageHere.let { if (it != null) it.from else fileLastMessage?.from }

    private val fileLastMessage: LastMessagePreview?
        get() = withFix(storedPreview)?.takeIf { it.knownKind != null }

    val isKnownEmpty: Boolean get() = !hasHadMessages && newestMessage == null && storedPreview == null

    private fun withFix(inFile: LastMessagePreview?): LastMessagePreview? =
        if (storedPreviewFix != null && storedPreviewFix.at == inFile?.at) storedPreviewFix.preview else inFile

    /**
     * What the conversation file is to have in place of [inFile]: the newest message here when it is read or our own and
     * our server has it, never an older one than the file's; otherwise what the file has, put right if that message was
     * edited, deleted or removed.
     */
    fun previewToStore(inFile: LastMessagePreview?): LastMessagePreview? {
        val current = withFix(inFile)
        val newest = newestMessage?.takeIf { it.isConfirmed && (it.isMine || it.at.toInstant() <= lastRead) } ?: return current
        return when {
            current != null && current.at > newest.at -> current
            // A kind this app doesn't know: a newer app may have stored it.
            newest.preview == null -> current?.takeIf { it.at == newest.at }
            else -> newest.preview
        }
    }

    private val owesPreview: Boolean get() = previewToStore(storedPreview) != storedPreview

    /**
     * The one place a row's last message is set. [newest] is the newest message on this device from now on; [heard] the
     * one that arrived or changed, when that is another; [removedAt] the time of one that is gone.
     *
     * Marks the conversation for a write only when the message in the file was edited, deleted or removed, or when our
     * server got one sent from this device. Another one waits for the read time: marking it here would have each of a
     * person's devices write the file for every message that arrives.
     */
    fun withNewestMessage(
        newest: LastMessageHere?,
        heard: LastMessageHere? = newest,
        removedAt: UnixTimeUtc? = null,
    ): ConversationUiModel {
        val stored = storedPreview
        val fix = when {
            stored == null -> null
            stored.at == removedAt -> StoredPreviewFix(removedAt, newest?.takeIf { it.isConfirmed }?.preview)
            // Never for a difference alone: an app version that words a preview differently would write every chat at each start.
            stored.at == heard?.at && heard.isEditedOrDeleted && heard.preview != null && (heard.isConfirmed || heard.preview.knownKind == LastMessageKind.Deleted) ->
                StoredPreviewFix(heard.at, heard.preview).takeIf { it.preview != stored }
            else -> storedPreviewFix
        }
        val isSentFromHere = heard != null && heard.isMine && heard.isConfirmed &&
            newestMessage?.at == heard.at && !newestMessage.isSent
        val next = copy(newestMessage = newest, storedPreviewFix = fix)
        return if (!dirty && (fix != null || isSentFromHere) && next.owesPreview) next.copy(dirty = true) else next
    }

    /** True when this conversation is a group — either tagged or legacy (>2 participants). */
    val isGroupConversation: Boolean
        get() = isGroup || isLegacyGroup

    val isWithSelf: Boolean
        get() = id == ChatProtocol.ConversationWithYourselfId


    fun getDisplayName(): String {
        if (isGroupConversation) return name

        if (name.isEmpty() || name.isBlank()) {
            return participants.firstOrNull()?.domainName ?: ""
        }
        return name
    }

    companion object {
        /**
         * Makes [msg] the newest message on this device, by [withNewestMessage].
         *
         * That is **unconditional** (only a newer preview in the conversation
         * file is shown instead of it); of the times, only the
         * [latestMessageTimestamp] sort key is protected against regression.
         * The single production caller is
         * [id.homebase.chat.services.convo.ConversationMapper.applyLastMessage]
         * on the cold-load / post-sync enrichment path, where the
         * `selectAllConversationPlusLastMessage` row IS the authority for "what
         * is the last message". The persisted
         * `localAppData.latestMessageTimestamp` seed can legitimately be
         * *newer* than the newest real message that query can return — under
         * the old `candidate >= latestMessageTimestamp` guard the preview lost
         * that comparison and the row rendered "No messages yet" next to a
         * correct timestamp (#1148). Live arrivals keep their own recency guard
         * in [id.homebase.chat.services.convo.applyIncomingMessageBump].
         *
         * Such a seed used to be routine, before #1153 made the live path leave
         * status messages alone. It can still occur: the seed is stamped
         * monotonically (`UnixTimeUtc.later`) into owner-synced localAppData, so
         * a status-derived value written by an older build — or by another of
         * the owner's devices still on one — never goes away. Keep the preview
         * unconditional.
         *
         * The candidate timestamp is driven by [latestTimestampOverrideMs]
         * when the caller knows the SQL-side userDate (e.g. from
         * `selectAllConversationPlusLastMessage`'s `msgUserDate` projection,
         * or from `HomebaseFile.sqlUserDateMs()` for files just written to
         * `DriveMainIndex`). This avoids the clamp inside
         * `ChatMessageStream.mapToMessageData`, which can drop
         * `MessageUiModel.userDate` below the SQL column when a peer's
         * `appData.userDate` exceeds `metadata.transitCreated` — and that
         * mismatch is what stuck Monica's unread badge at 1: the unread SQL
         * counted the row using the SQL userDate, but every read code path
         * advanced `lastReadTime` to the clamped (smaller) value.
         *
         * Falls back to `msg.userDate` when no override is supplied, matching
         * legacy behaviour for callers that haven't been migrated.
         */
        fun ConversationUiModel.updateWithLatestMessage(
            msg: MessageUiModel,
            activeUserDomain: OdinId?,
            latestTimestampOverrideMs: Long? = null,
        ): ConversationUiModel {
            val candidate = latestTimestampOverrideMs
                ?.let { Instant.fromEpochMilliseconds(it) }
                ?: msg.userDate
            return withNewestMessage(msg.asLastMessage(UnixTimeUtc(candidate), activeUserDomain))
                .copy(latestMessageTimestamp = maxOf(candidate, latestMessageTimestamp))
        }
    }
}
