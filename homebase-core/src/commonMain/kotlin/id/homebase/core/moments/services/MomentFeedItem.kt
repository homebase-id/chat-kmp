package id.homebase.core.moments.services

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.common.OdinId
import kotlin.uuid.Uuid

/**
 * Everything the feed list and detail screens need from a single moment, with
 * the on-disk header already deserialised. Drive-level fields stay raw so the
 * media widgets ([MomentMediaItem] / [MomentMediaGallery]) can render encrypted
 * payloads directly.
 */
data class MomentFeedItem(
    val id: Uuid,
    val fileId: Uuid,
    val driveId: Uuid,
    val keyHeader: KeyHeader,
    /** Whether the server stores the file encrypted: its payloads then need [keyHeader] and their own IVs. */
    val isEncrypted: Boolean,
    val payloads: List<PayloadDescriptor>,
    val description: String,
    val userDateMs: Long,
    /**
     * Server-side creation timestamp from the file metadata — i.e. when the
     * post was published. Distinct from [userDateMs], which falls back to the
     * EXIF "captured at" time when available. Drives the Timeline sort order
     * (newest *posted* first).
     */
    val createdMs: Long,
    val previewThumbnail: EmbeddedThumb?,
    /**
     * Embedded reaction summary on the moment file. Drives the per-emoji
     * count chips on the detail screen.
     */
    val reactionPreview: ReactionSummary?,
    /**
     * Original sender on the receiving drive; null on the sender's own drive
     * (the server populates this only for inbound transfers). Same convention
     * as `MomentCommentItem.senderOdinId`.
     */
    val senderOdinId: OdinId?,
    /**
     * Identity that authored the post. Unlike [senderOdinId] this is populated
     * on the author's *own* drive copy too (the optimistic writer stamps self,
     * and the server preserves it across transfer), so it is the reliable
     * signal of "whose face to show" for the feed avatar — for the user's own
     * moments [senderOdinId] comes back null after sync but [originalAuthor]
     * still resolves to self. Null only on legacy posts that pre-date the field.
     */
    val originalAuthor: OdinId?,
    /**
     * Current header version tag, needed to submit an in-place edit (e.g. a
     * description edit via [MomentsSource.editDescription], which
     * guards against a stale write by rejecting a mismatched tag). Null on a
     * still-optimistic local write that hasn't been assigned a tag yet.
     */
    val versionTag: Uuid?,
    /**
     * Emojis the current user has already reacted with on this moment. Read
     * from `fileMetadata.localAppData.localReactions` (the per-user mirror
     * the [id.homebase.chat.services.outbox.OptimisticWriter] maintains) and
     * decoded to bare emoji glyphs.
     *
     * Drives:
     *  - "I've reacted" indication on the detail screen's heart / flame
     *    action buttons (filled vs outlined).
     *  - The feed card's double / triple-tap reaction overlay so it can
     *    play a *remove* animation when the toggle takes the reaction away
     *    instead of adding it.
     */
    val ownReactions: List<String>,
    val inChat: MomentInChat,
)
