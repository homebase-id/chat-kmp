package id.homebase.core.ui.screens.moments

import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.core.moments.services.MomentCommentItem
import id.homebase.core.moments.services.MomentFeedItem
import id.homebase.core.moments.services.MomentRemoval
import id.homebase.core.util.AlbumSaveResult
import kotlin.uuid.Uuid

data class MomentDetailUiState(
    val moment: MomentFeedItem? = null,
    val removal: MomentRemoval? = null,
    val isLoading: Boolean = true,
    val fullScreenOverlay: FullScreenOverlay? = null,
    /**
     * Payload key the detail carousel should land on when first opened —
     * forwarded from the route. Null (or unmatched at render time) starts
     * the pager at page 0.
     */
    val initialPayloadKey: String? = null,

    /** Live comment list for this moment, newest-first (matches the service emit order). */
    val comments: List<MomentCommentItem> = emptyList(),
    /**
     * Self-identity used for "is this comment mine?" checks. Null while
     * credentials are still loading; UI should treat that as "not mine"
     * until it lands.
     */
    val selfOdinId: OdinId? = null,
    /**
     * True while the moment's description is being edited inline in the detail
     * panel. Only the author (see [isMine]) can enter this state. [descriptionDraft]
     * holds the in-progress text; [isSavingDescription] is set while the
     * `updateMoment` write is in flight.
     */
    val isEditingDescription: Boolean = false,
    val descriptionDraft: String = "",
    val isSavingDescription: Boolean = false,

    /**
     * Quick-react emoji set surfaced in the moment's reactions row and the
     * per-comment react affordance. Sourced from `UserPreferences.preferredUserReactions`
     * (same store the chat composer reads). Empty when the user hasn't
     * customised — UI falls back to a sensible built-in set.
     */
    val userDefaultReactions: List<String> = emptyList(),

    /** Whether the active user shared this moment: only they may edit its description. */
    val isMine: Boolean = false,

    /** True while the delete request is in flight. */
    val isDeleting: Boolean = false,

    /**
     * True while the "Save current" flow is decrypting (and, for HLS video,
     * remuxing) the visible carousel payload to a cache file. Drives the
     * overflow-menu spinner so the user knows the save is in progress — the
     * decrypt/remux is the slow part; the device-gallery write that follows is
     * near-instant.
     */
    val isSavingMedia: Boolean = false,

    /**
     * True while the "Share" flow is decrypting (and, for HLS video, remuxing)
     * the visible payload into the share_outbound dir before the OS share sheet
     * opens. Drives the same overflow-menu spinner as [isSavingMedia].
     */
    val isSharingMedia: Boolean = false,

    /** Who made it a moment in the chat, and when; null while the moment hasn't loaded. */
    val sharedWith: SharedWithDisplay? = null,

    /**
     * Whether the "who reacted" bottom sheet is open. Opening it triggers
     * an on-demand fetch via `MomentsSource.getReactionsForMoment` so
     * the sheet only pays the round-trip when the user actually asks. The
     * chips above the sheet keep using `moment.reactionPreview`, which is
     * already live-updated by the feed.
     */
    val showReactionsSheet: Boolean = false,

    /** True while a reaction-list fetch is in flight. */
    val isReactionsLoading: Boolean = false,

    /**
     * Per-reactor rows for the bottom sheet — one entry per (odinId, emoji)
     * pair returned by the server. Resolved against the user's contact list
     * for display names so the sheet matches chat's MessageInfo "Reactions"
     * section visually and semantically.
     */
    val reactions: List<MomentReactionUiModel> = emptyList(),
)

/**
 * One row in the "who reacted" bottom sheet. Shape mirrors chat's
 * `ReactionUiModel` in MessageInfoUiState — same fields, same render — but
 * lives in the moments namespace so the surfaces can evolve independently.
 */
data class MomentReactionUiModel(
    val odinId: OdinId,
    val displayName: String,
    val emoji: String,
)

/** Who made it a moment in the chat (null: me), and for a mark who sent the photos (null: me). */
data class SharedWithDisplay(val sharedBy: String?, val sentBy: String?, val isMarked: Boolean, val sharedAtMs: Long)

sealed interface MomentDetailUiAction {
    /**
     * Tap on a payload in the carousel. Routes by contentType to either
     * [FullScreenOverlay.ViewMessageData] (image) or
     * [FullScreenOverlay.VideoPlayerData] (video). Other types currently
     * fall through with no action.
     */
    data class MediaClicked(val payloadKey: String) : MomentDetailUiAction

    /** Dismiss whichever full-screen viewer is showing. */
    data object CloseFullScreenOverlay : MomentDetailUiAction

    /**
     * Edit the moment's own description (owner-only). Start seeds the draft
     * with the current description; Save commits via `updateMoment`; Cancel
     * discards.
     */
    data object StartEditDescription : MomentDetailUiAction
    data class DescriptionDraftChanged(val text: String) : MomentDetailUiAction
    data object SaveDescriptionEdit : MomentDetailUiAction
    data object CancelDescriptionEdit : MomentDetailUiAction

    /** Toggle a reaction on the moment itself. */
    data class ToggleReactionOnMoment(val emoji: String) : MomentDetailUiAction

    /** Toggle a reaction on one of the comments under this moment. */
    data class ToggleReactionOnComment(val commentId: Uuid, val emoji: String) : MomentDetailUiAction

    /** Overflow-menu removal ([MomentDetailUiState.removal]) tapped. */
    data object RequestDeleteMoment : MomentDetailUiAction

    /**
     * Share-button tap in the full-screen image viewer. Decrypts the payload,
     * writes a cleartext copy into the share_outbound sweep dir, and emits
     * [MomentDetailUiEvent.ShareFileReady] for the screen to hand to the
     * platform share sheet.
     */
    data class ShareMedia(val payloadKey: String) : MomentDetailUiAction

    /**
     * Overflow-menu "Save current" tapped. Decrypts the given carousel payload
     * (the one currently on screen) and saves it to the album, an HLS video as
     * an MP4; [MomentDetailUiEvent.MediaSaveRefused] when the album won't take it.
     */
    data class SaveMedia(val payloadKey: String) : MomentDetailUiAction

    /** Open the "who reacted" bottom sheet and fetch the reactor list. */
    data object OpenReactionsSheet : MomentDetailUiAction

    /** Dismiss the "who reacted" bottom sheet. */
    data object DismissReactionsSheet : MomentDetailUiAction

    /** Back to the chat, at the moment's message or status line. */
    data object ShowInChat : MomentDetailUiAction
}

sealed interface MomentDetailUiEvent {
    data class DescriptionEditFailed(val message: String?) : MomentDetailUiEvent
    data class ReactionFailed(val message: String?) : MomentDetailUiEvent

    /** Delete completed — screen should pop back to the feed. */
    data object MomentDeleted : MomentDetailUiEvent
    data class DeleteFailed(val message: String?) : MomentDetailUiEvent

    /**
     * Decrypted (and, for HLS, remuxed) payload is written to [filePath] under
     * the share_outbound sweep dir; the screen hands it to the platform share
     * sheet. [caption] is the moment's description, attached so single-file +
     * text shares carry the words alongside the media (best-effort per target).
     */
    data class ShareFileReady(
        val filePath: String,
        val caption: String?,
    ) : MomentDetailUiEvent
    data class ShareFailed(val message: String?) : MomentDetailUiEvent

    data class MediaSaveRefused(val refused: AlbumSaveResult.Refused) : MomentDetailUiEvent
    data class MediaSaveFailed(val message: String?) : MomentDetailUiEvent

    /** Already saved, at [location] (a folder name or a path). */
    data class MediaSaved(val location: String) : MomentDetailUiEvent
}
