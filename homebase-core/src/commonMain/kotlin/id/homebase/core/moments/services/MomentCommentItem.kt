package id.homebase.core.moments.services

import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.common.OdinId
import kotlin.uuid.Uuid

/** What the comment list needs from one comment. */
data class MomentCommentItem(
    val id: Uuid,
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
    /**
     * Embedded reaction summary on the comment file. Drives the per-emoji
     * count pill under the comment body.
     */
    val reactionPreview: ReactionSummary?,
)
