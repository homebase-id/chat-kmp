package id.homebase.core.ui.screens.feed

import androidx.compose.runtime.Immutable
import id.homebase.api.common.OdinId
import id.homebase.api.sync.FirstSync
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.widget.ReactionDisplayItem

// [errorMessage] separates "the read blew up" from "you follow nobody", which otherwise both render as the
// empty-feed state. Its text is diagnostic, never rendered — the error state is written from string resources.
// [reactorsSheet] null == sheet closed; non-null (even empty) == open.
@Immutable
data class FeedTimelineUiState(
    val isLoading: Boolean = false,
    val firstSync: FirstSync = FirstSync.Ended,
    val posts: List<FeedPostItem> = emptyList(),
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
    val endReached: Boolean = false,
    val isLoadingMore: Boolean = false,
    val reactorsSheet: List<ReactionDisplayItem>? = null,
    val isReactorsLoading: Boolean = false,
    val reactorsCounts: Map<String, Int> = emptyMap(),
    val reactorsFailure: ReactorsFailure? = null,
    val selfOdinId: OdinId? = null,
)
