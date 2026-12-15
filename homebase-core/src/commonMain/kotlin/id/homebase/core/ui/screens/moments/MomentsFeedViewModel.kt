package id.homebase.core.ui.screens.moments

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.core.moments.MomentsAlbumZoom
import id.homebase.core.moments.MomentsPreferences
import id.homebase.core.moments.MomentsViewMode
import id.homebase.core.moments.services.MomentFeedItem
import id.homebase.core.moments.services.MomentsLoad
import id.homebase.core.moments.services.MomentsSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

/** Thin wrapper over a [MomentsSource] for the feed screen. */
class MomentsFeedViewModel(
    val momentsSource: MomentsSource,
    ownerSessionRepository: OwnerSessionRepository,
    private val momentsPreferences: MomentsPreferences,
) : ViewModel() {

    // Seeded from the service's snapshot so a re-entry never shows a first frame with no moments.
    private val _uiState = MutableStateFlow(
        MomentsFeedUiState(
            moments = sortedFor(momentsSource.load.value.moments, momentsPreferences.viewMode.value),
            viewMode = momentsPreferences.viewMode.value,
            feedPaneWidth = momentsPreferences.feedPaneWidthDp.value?.dp,
            isLoading = momentsSource.load.value.state == MomentsLoad.State.Loading,
            loadFailed = momentsSource.load.value.state == MomentsLoad.State.Failed,
        )
    )
    val uiState: StateFlow<MomentsFeedUiState> = _uiState.asStateFlow()

    companion object {
        private const val TAG = "MomentsFeedViewModel"
    }

    /**
     * Fire-and-forget reaction toggle from the feed (double/triple-tap
     * gestures on a moment card). Uses the same toggle semantics as the
     * detail screen — tap-to-add, tap-again-to-remove — so the visual
     * pulse in [ChatMomentsScreen] is the
     * user's confirmation that their tap registered, not a strict "added"
     * signal.
     */
    fun addReaction(momentId: Uuid, emoji: String) {
        viewModelScope.launch {
            try {
                momentsSource.toggleReactionOnMoment(momentId, emoji)
            } catch (t: Throwable) {
                Logger.e(throwable = t, tag = TAG) {
                    "addReaction failed for moment=$momentId emoji=$emoji: ${t.message}"
                }
            }
        }
    }

    fun setFeedPaneWidth(width: Dp) {
        viewModelScope.launch { momentsPreferences.setFeedPaneWidthDp(width.value) }
    }

    fun setViewMode(mode: MomentsViewMode) {
        viewModelScope.launch {
            momentsPreferences.setViewMode(mode)
        }
    }

    /**
     * Update the album-view zoom level. Session-only — see [MomentsAlbumZoom]
     * for why this isn't routed through [MomentsPreferences].
     */
    fun setAlbumZoom(zoom: MomentsAlbumZoom) {
        _uiState.update { it.copy(albumZoom = zoom) }
    }

    init {
        viewModelScope.launch {
            momentsPreferences.feedPaneWidthDp.collect { dp ->
                _uiState.update { it.copy(feedPaneWidth = dp?.dp) }
            }
        }
        // The service emits in its own canonical order (by userDate). The view
        // mode preference picks between Timeline (sort by post creation) and
        // Album (sort by userDate) — applying the sort here keeps the service
        // ignorant of UI preferences.
        viewModelScope.launch {
            var lastSize = -1
            var lastNewestId: String? = null
            combine(momentsSource.load, momentsPreferences.viewMode, ::Pair).collect { (load, mode) ->
                val sorted = sortedFor(load.moments, mode)
                _uiState.update {
                    it.copy(
                        moments = sorted,
                        viewMode = mode,
                        isLoading = load.state == MomentsLoad.State.Loading,
                        loadFailed = load.state == MomentsLoad.State.Failed,
                    )
                }
                // Diagnostic: log every size/head change so we can confirm the
                // feed VM is propagating source updates into uiState.
                val newest = sorted.firstOrNull()
                val newestId = newest?.id?.toString()
                if (sorted.size != lastSize || newestId != lastNewestId) {
                    Logger.d(tag = TAG) {
                        "uiState moments updated: count=${sorted.size} mode=$mode " +
                            "newest=$newestId sender=${newest?.senderOdinId?.domainName ?: "self"}"
                    }
                    lastSize = sorted.size
                    lastNewestId = newestId
                }
            }
        }

        viewModelScope.launch {
            ownerSessionRepository.user.collect { session ->
                _uiState.update { it.copy(selfOdinId = session?.odinId) }
            }
        }
    }

    private fun sortedFor(list: List<MomentFeedItem>, mode: MomentsViewMode): List<MomentFeedItem> = when (mode) {
        // Reels mirrors Timeline ordering — newest posted first.
        MomentsViewMode.Timeline,
        MomentsViewMode.Reels -> list.sortedByDescending { it.createdMs }
        MomentsViewMode.Album -> list.sortedByDescending { it.userDateMs }
    }
}
