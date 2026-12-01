package id.homebase.core.ui.screens.feed

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.TextFieldValue
import io.github.vinceglb.filekit.PlatformFile
import id.homebase.api.common.OdinId
import id.homebase.core.feed.services.CanReact
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.core.feed.services.authorOdinId
import id.homebase.core.widget.ReactionDisplayItem

// [isLoading] is intentionally NOT defaulted to true: the seed handed to stateIn(WhileSubscribed) is re-used on
// every re-subscription, so a true default flashes the spinner over already-loaded content.
data class PostDetailUiState(
    val post: FeedPostItem? = null,
    val comments: List<PostCommentItem> = emptyList(),
    val isLoadingComments: Boolean = false,
    val isLoading: Boolean = false,
    val replyingTo: PostCommentItem? = null,
    /** Null while credentials are still loading; the UI treats that as "not mine" until it lands. */
    val selfOdinId: OdinId? = null,
    /** Null while still resolving — render nothing rather than flashing a denial that turns into an allow. */
    val canReact: CanReact? = null,
    val displayNames: Map<OdinId, String> = emptyMap(),
    /** Null when the sheet is closed; non-null (even empty) means it is showing. */
    val reactorsSheet: List<ReactionDisplayItem>? = null,
    val isReactorsLoading: Boolean = false,
    val reactorsCounts: Map<String, Int> = emptyMap(),
    val errorMessage: String? = null,
) {
    // Answering a top-level comment needs no mention: the thread already says who it answers.
    val replyMention: OdinId?
        get() = replyingTo?.takeIf { it.replyToId != null }?.authorOdinId?.takeIf { selfOdinId != null && it != selfOdinId }
}

// Held by the caller when the composer can be disposed under an unsent draft.
class CommentDraft {
    var field by mutableStateOf(TextFieldValue())
    var pickedImage by mutableStateOf<PlatformFile?>(null)
}
