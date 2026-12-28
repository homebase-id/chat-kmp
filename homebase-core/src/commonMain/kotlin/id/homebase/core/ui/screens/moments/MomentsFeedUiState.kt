package id.homebase.core.ui.screens.moments

import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.Immutable
import id.homebase.api.client.auth.OwnerSession
import id.homebase.core.moments.services.MomentFeedItem

@Immutable
data class MomentsFeedUiState(
    val moments: List<MomentFeedItem> = emptyList(),
    // An empty list alone can't tell "not loaded yet" from "no moments".
    val isLoading: Boolean = false,
    val loadFailed: Boolean = false,
    val ownerSession: OwnerSession? = null,
    val feedPaneWidth: Dp? = null,
)
