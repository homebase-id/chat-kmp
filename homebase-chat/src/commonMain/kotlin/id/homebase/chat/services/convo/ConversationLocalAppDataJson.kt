package id.homebase.chat.services.convo

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.data.LastMessagePreview
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlin.time.Instant
import kotlin.uuid.Uuid

@Serializable
data class ConversationLocalAppDataJson(
    /**
     * DEPRECATED: But we still needed for backwards compatibility. Remove it after April Launch
     * 2026
     */
    @Transient
    val conversationId: Uuid =
        Uuid.Companion.NIL, // TODO: Obsolete, ignore. Same as uniqueId for conversation
    val lastReadTime: UnixTimeUtc? = null,
    val lastExitedAt: UnixTimeUtc? = null,
    /**
     * Baseline for auto-unarchive; null on threads archived before this field
     * existed. `fileMetadata.updated` can't stand in — `updateLocalTags` stamps
     * `updated + 1ms`, a version counter, not a wall clock.
     */
    val archivedAt: UnixTimeUtc? = null,
    /** When a deleted conversation was deleted, once a later write has moved its file's own time; see [deletedSince]. */
    val deletedAt: UnixTimeUtc? = null,
    /**
     * Sort key for the conversation list: the userDate of the most recent
     * message known the last time this conversation was stamped. It rides
     * along with the [lastReadTime] writeback (no separate push), so it is
     * refreshed whenever the conversation is read or sent to.
     *
     * [ConversationMapper.mapToBasic] reads it so the cold-load / post-sync
     * basic list lands in last-message order without waiting for the enrich
     * JOIN. Null for never-stamped or message-less threads, which fall back to
     * `fileMetadata.created`. May lag for a thread that received an unread
     * message since its last stamp — the enrich pass corrects that.
     */
    val latestMessageTimestamp: UnixTimeUtc? = null,
    /**
     * When the last message read here reached our own server. Not [lastReadTime], which is by the sender's clock, nor
     * the message's modified time, which a reaction moves past messages not read yet. A device moves it only forward,
     * but one with an older copy, or an app that doesn't know it, can put back an older one or none.
     */
    val lastReadArrivedAt: UnixTimeUtc? = null,
    /** The last message, for a device that hasn't loaded any; see [ConversationMapper.previewToStore]. */
    val lastMessagePreview: LastMessagePreview? = null,
    /**
     * Unsent composer text for this conversation (markdown), persisted so it
     * survives leaving the thread / an app kill and syncs across the owner's own
     * devices — never distributed to peers (it rides `localAppData.content`, not
     * `appData.content`). Null when there is no draft. Paired with
     * [draftUpdatedAt] for last-write-wins conflict resolution (#1122).
     */
    val draft: String? = null,
    /** When [draft] was last written, for last-write-wins across devices. */
    val draftUpdatedAt: UnixTimeUtc? = null,
    /** The server time of the newest moment I've opened here; only moves forward. */
    val momentsSeenUpTo: UnixTimeUtc? = null,
)

/** What a conversation's file has of our own; null when it has nothing, or nothing readable. */
internal fun HomebaseFile.conversationLocalAppData(): ConversationLocalAppDataJson? = fileMetadata.localAppData?.content?.let {
    try {
        OdinSystemSerializer.deserialize<ConversationLocalAppDataJson>(it)
    } catch (_: Throwable) {
        null
    }
}

/** When our server took the deletion of this file's conversation. */
internal fun HomebaseFile.deletedSince(): UnixTimeUtc = conversationLocalAppData()?.deletedAt ?: fileMetadata.updated

/** When it was archived or deleted; null for any other, and for one archived before apps kept the time. */
internal fun HomebaseFile.awaySince(): Instant? =
    (if (isSoftDeleted()) deletedSince() else conversationLocalAppData()?.archivedAt)?.toInstant()

/** A deleted conversation's file stays: true while it still has a draft or the last message's preview. */
internal fun HomebaseFile.isDeletedWithTexts(): Boolean =
    isSoftDeleted() && conversationLocalAppData().let { it?.draft != null || it?.lastMessagePreview != null }

/**
 * Apply a draft edit with last-write-wins semantics: a stamp whose [updatedAt]
 * is older than the draft we already hold is dropped (a stale device replaying
 * an edit can't clobber a fresher one); an equal-or-newer stamp wins. A blank
 * draft normalises to null (the cleared state), so clearing on send — which
 * stamps `now()` — always wins. #1122.
 */
fun ConversationLocalAppDataJson.withDraftLww(
    draft: String?,
    updatedAt: UnixTimeUtc,
): ConversationLocalAppDataJson =
    if (draftUpdatedAt != null && updatedAt.milliseconds < draftUpdatedAt.milliseconds) this
    else copy(draft = draft?.ifBlank { null }, draftUpdatedAt = updatedAt)
