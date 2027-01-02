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
     * True when [lastRead] has advanced locally but that advance hasn't been
     * pushed to the server yet. The deferred lastRead writeback flush walks
     * the conversation list, pushes the dirty ones, and clears the flag.
     * Bookkeeping for the writeback — not rendered by the UI.
     */
    val dirty: Boolean = false,
    val avatarModel: ConversationAvatarModel,
    val newestMessage: LastMessageHere? = null,
    /** What the conversation file has of its last message, or will once [previewDue] is written. */
    val storedPreview: LastMessagePreview? = null,
    /** The file's preview may have to change; what to is asked of the messages when it is written. */
    val previewDue: Boolean = false,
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
    /** When it was archived or deleted. Null for any other, and for one archived before apps kept the time. */
    val awaySince: Instant? = null,
    /** Server-stamped last-modified time of the conversation file (fileMetadata.updated). */
    val fileUpdated: Instant = Instant.fromEpochMilliseconds(0),
    /** Our server has no version of the conversation file yet. */
    val isOnlyOnDevice: Boolean = false,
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
     * its current [lastRead] still equals [pushedMs] (i.e. nothing advanced
     * while the writeback was in flight). If a newer advance landed, it stays
     * dirty so the newer value gets pushed next round. Compare-and-clear, expressed
     * on the entity so the "still at the pushed value?" rule lives with the data.
     */
    fun clearedDirtyIfUnchanged(pushedMs: Long): ConversationUiModel =
        if (dirty && lastRead.toEpochMilliseconds() == pushedMs) copy(dirty = false) else this

    /**
     * Reconcile this (local) model's [lastRead] + [dirty] against a
     * [remoteLastRead] carried by a conversation file just received from the
     * network (a peer device's mark-as-read, or our own pushed advance echoing
     * back). [lastRead] never regresses — take the max. [dirty] (we still owe
     * the server a push) is kept ONLY while our local read still leads the
     * remote; once the remote catches up (remote >= local) the server already
     * has our position, so the flag is stale — clear it.
     */
    fun reconciledWithRemoteLastRead(remoteLastRead: Instant): ConversationUiModel =
        copy(
            lastRead = maxOf(lastRead, remoteLastRead),
            dirty = dirty && lastRead > remoteLastRead,
        )

    /** The later of what this device has and what the file has; at the same time it is the same message, and this device's says more. */
    val lastMessageHere: LastMessageHere?
        get() = newestMessage?.takeIf { newest ->
            shows(newest.at) && fileLastMessage.let { it == null || newest.at >= it.at }
        }

    /** What the row says, or null when that isn't known: no message here nor in the file, or of a kind this app doesn't know. */
    val lastMessage: LastMessagePreview?
        get() = lastMessageHere.let { if (it != null) it.preview else fileLastMessage }

    val lastMessageFrom: OdinId? get() = lastMessageHere.let { if (it != null) it.from else fileLastMessage?.from }

    private val fileLastMessage: LastMessagePreview?
        get() = storedPreview?.takeIf { it.knownKind != null && shows(it.at) }

    /** What was sent after we left or were removed shows neither in the chat nor in its row. */
    val shownUntilMs: Long get() = exitedAt?.toEpochMilliseconds() ?: Long.MAX_VALUE

    fun shows(sentAt: UnixTimeUtc): Boolean = sentAt.milliseconds <= shownUntilMs

    val isKnownEmpty: Boolean get() = !hasHadMessages && newestMessage == null && storedPreview == null && conversationState != ConversationState.Invalid

    /** [storedPreview] now that [file] was read; one still to be written here is ahead of it. */
    fun storedPreviewAfter(file: ConversationUiModel): LastMessagePreview? = if (previewDue) storedPreview else file.storedPreview

    /**
     * The one place a row's last message is set. [newest] is the newest message on this device from now on; [heard] the
     * one that arrived or changed, when that is another; [removedAt] the time of one that is gone.
     *
     * A preview is due only when the file's message was edited, deleted or removed, or our server got one sent from
     * here: for any other, each of a person's devices would write the file for every message that arrives.
     */
    fun withNewestMessage(
        newest: LastMessageHere?,
        heard: LastMessageHere? = newest,
        removedAt: UnixTimeUtc? = null,
    ): ConversationUiModel {
        val stored = if (storedPreview?.at == removedAt) null else storedPreview?.correctedBy(heard)
        val isSentFromHere = heard != null && heard.isMine && heard.isConfirmed &&
            newestMessage?.at == heard.at && !newestMessage.isSent
        return copy(newestMessage = newest, storedPreview = stored, previewDue = previewDue || stored != storedPreview || isSentFromHere)
    }

    /** True when this conversation is a group — either tagged or legacy (>2 participants). */
    val isGroupConversation: Boolean
        get() = isGroup || isLegacyGroup

    val isWithSelf: Boolean
        get() = id == ChatProtocol.ConversationWithYourselfId

    /** The other person of a 1:1, or null. [participants] holds us too, and first in a chat they started. */
    fun peerOf(self: OdinId?): OdinId? =
        if (self == null || isGroupConversation || isWithSelf) null else participants.firstOrNull { it != self }

    fun getDisplayName(): String {
        if (isGroupConversation) return name

        if (name.isEmpty() || name.isBlank()) {
            return participants.firstOrNull()?.domainName ?: ""
        }
        return name
    }

    companion object {
        /**
         * Makes [msg] the newest message on this device, whatever the row's time says: the query that found it is the
         * authority, and the time in the conversation file can be newer than any message. The row's time never
         * goes back.
         *
         * Pass the SQL-side userDate in [latestTimestampOverrideMs]: `MessageUiModel.userDate` is clamped and can be
         * earlier, and unread messages are counted by the SQL one.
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
