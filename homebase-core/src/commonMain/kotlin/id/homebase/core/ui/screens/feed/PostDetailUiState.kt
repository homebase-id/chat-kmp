package id.homebase.core.ui.screens.feed

import id.homebase.api.common.OdinId
import id.homebase.api.sync.FirstSync
import id.homebase.core.feed.services.CanReact
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.core.feed.services.authorOdinId
import id.homebase.core.widget.ReactionDisplayItem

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
    val reactorsFailure: ReactorsFailure? = null,
    val errorMessage: String? = null,
    /** Why the post didn't load from its author; null while loading, once loaded, or when it isn't a quoted post. */
    val loadFailure: PostLoadFailure? = null,
    /** Feed's drives couldn't be synced, so whether the post is on them isn't known. */
    val syncFailure: FirstSync.Failed? = null,
    /** A quoted post's page on the author's site, the way out when the app can't load it. */
    val webLink: String? = null,
    /** Read from its author over peer: commenting needs the post on our drives, so it stays read-only here. */
    val readFromAuthor: Boolean = false,
) {
    // Answering a top-level comment needs no mention: the thread already says who it answers.
    val replyMention: OdinId?
        get() = replyingTo?.takeIf { it.replyToId != null }?.authorOdinId?.takeIf { selfOdinId != null && it != selfOdinId }
}

internal fun PostDetailUiState.displayNameFor(odinId: OdinId?): String =
    odinId?.let { id -> displayNames[id]?.takeIf { it.isNotBlank() } } ?: odinId?.domainName.orEmpty()
