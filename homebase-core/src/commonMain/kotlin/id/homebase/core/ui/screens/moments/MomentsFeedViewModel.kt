package id.homebase.core.ui.screens.moments

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.core.moments.MomentsPreferences
import id.homebase.core.moments.services.MomentFeedItem
import id.homebase.core.moments.services.MomentsLoad
import id.homebase.core.moments.services.MomentsSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

/**
 * Thin wrapper over a [MomentsSource] for the feed screen.
 */
class MomentsFeedViewModel(
    private val momentsSource: MomentsSource,
    ownerSessionRepository: OwnerSessionRepository,
    private val momentsPreferences: MomentsPreferences,
) : ViewModel() {

    // Seeded from the service's snapshot so a re-entry never shows a first frame with no moments.
    private val _uiState = MutableStateFlow(
        MomentsFeedUiState(
            moments = newestFirst(momentsSource.load.value.moments),
            feedPaneWidth = momentsPreferences.feedPaneWidthDp.value?.dp,
            isLoading = momentsSource.load.value.state == MomentsLoad.State.Loading,
            loadFailed = momentsSource.load.value.state == MomentsLoad.State.Failed,
        )
    )
    val uiState: StateFlow<MomentsFeedUiState> = _uiState.asStateFlow()

    companion object {
        private const val TAG = "MomentsFeedViewModel"
    }

    /** Fire-and-forget toggle: adds my reaction, or removes it if it's there. */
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

    /** Newest first: the source skips what can't be unseen, and an older one can't move the seen-up-to back. */
    fun markShown(moments: List<MomentFeedItem>) {
        viewModelScope.launch {
            try {
                moments.forEach { momentsSource.markShown(it) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Logger.e(throwable = e, tag = TAG) { "markShown failed for ${moments.size} moments" }
            }
        }
    }

    fun setFeedPaneWidth(width: Dp) {
        viewModelScope.launch { momentsPreferences.setFeedPaneWidthDp(width.value) }
    }

    init {
        viewModelScope.launch {
            momentsPreferences.feedPaneWidthDp.collect { dp ->
                _uiState.update { it.copy(feedPaneWidth = dp?.dp) }
            }
        }
        viewModelScope.launch {
            var lastSize = -1
            var lastNewestId: String? = null
            momentsSource.load.collect { load ->
                val sorted = newestFirst(load.moments)
                _uiState.update {
                    it.copy(
                        moments = sorted,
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
                        "uiState moments updated: count=${sorted.size} " +
                            "newest=$newestId sender=${newest?.senderOdinId?.domainName ?: "self"}"
                    }
                    lastSize = sorted.size
                    lastNewestId = newestId
                }
            }
        }

        viewModelScope.launch {
            ownerSessionRepository.user.collect { session ->
                _uiState.update { it.copy(ownerSession = session) }
            }
        }
    }

    private fun newestFirst(list: List<MomentFeedItem>) = list.sortedByDescending { it.createdMs }
}
