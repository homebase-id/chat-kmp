package id.homebase.core.moments.services

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.common.OdinId
import kotlin.uuid.Uuid

/**
 * Everything a comment list/item needs from a single comment file. Drive-level
 * fields stay raw so media widgets can render encrypted payloads directly.
 */
data class MomentCommentItem(
    val id: Uuid,
    val momentId: Uuid,
    val senderOdinId: OdinId?,
    /**
     * Pre-resolved sender display name baked in at sync/cold-load time —
     * mirrors `MessageUiModel.displayName` on chat. Contact-list name when
     * known, raw `domainName` otherwise, empty string when senderOdinId is
     * null (own-side copies of the file where the server doesn't stamp a
     * sender). Resolved once at mapping, not on every UI recomposition.
     */
    val displayName: String,
    val body: String,
    val userDateMs: Long,
    val fileId: Uuid,
    val driveId: Uuid,
    val keyHeader: KeyHeader,
    val payloads: List<PayloadDescriptor>,
    val previewThumbnail: EmbeddedThumb?,
    /** Null hides the comment's edit and delete. */
    val versionTag: Uuid?,
    /**
     * Embedded reaction summary on the comment file. Drives the per-emoji
     * count pill under the comment body.
     */
    val reactionPreview: ReactionSummary?,
)

