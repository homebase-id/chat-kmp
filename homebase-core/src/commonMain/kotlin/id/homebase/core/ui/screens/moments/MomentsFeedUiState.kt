package id.homebase.core.ui.screens.moments

import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.Immutable
import id.homebase.api.common.OdinId
import id.homebase.core.moments.MomentsAlbumZoom
import id.homebase.core.moments.MomentsViewMode
import id.homebase.core.moments.services.MomentFeedItem

@Immutable
data class MomentsFeedUiState(
    val moments: List<MomentFeedItem> = emptyList(),
    // An empty list alone can't tell "not loaded yet" from "no moments".
    val isLoading: Boolean = false,
    val loadFailed: Boolean = false,
    val selfOdinId: OdinId? = null,
    val viewMode: MomentsViewMode = MomentsViewMode.Timeline,
    val albumZoom: MomentsAlbumZoom = MomentsAlbumZoom.Day,
    val feedPaneWidth: Dp? = null,
)
