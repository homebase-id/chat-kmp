package id.homebase.core.ui.screens.feed

import id.homebase.api.client.FailureKind
import id.homebase.api.client.serverReason
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostReactionService
import id.homebase.core.widget.ReactionDisplayItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// [list] null == closed, non-null (possibly empty) == open; a failed load stays open with [failure].
internal data class ReactorsState(
    val list: List<ReactionDisplayItem>? = null,
    val loading: Boolean = false,
    /** Exact per-emoji tallies off the post header; a roster read is capped at one page. */
    val counts: Map<String, Int> = emptyMap(),
    val failure: ReactorsFailure? = null,
)

data class ReactorsFailure(val kind: FailureKind, val reason: String?)

// One load at a time: opening or dismissing cancels the one in flight, so it can't fill a sheet opened for another post.
internal class ReactorsSheet(private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(ReactorsState())
    val state: StateFlow<ReactorsState> = _state.asStateFlow()

    private var load: Job? = null
    private var again: (() -> Unit)? = null

    fun show(
        counts: Map<String, Int>,
        onFailure: (Exception) -> Unit,
        fetch: suspend () -> List<ReactionDisplayItem>,
    ) {
        load?.cancel()
        again = { show(counts, onFailure, fetch) }
        val opened = ReactorsState(list = emptyList(), loading = true, counts = counts)
        _state.value = opened
        load = scope.launch {
            val reactors = try {
                fetch()
            } catch (e: Exception) {
                // Only our own cancellation stays silent; a torn-down client's CancellationException is a failure.
                ensureActive()
                _state.value = opened.copy(loading = false, failure = ReactorsFailure(FailureKind.of(e), e.serverReason() ?: e.message))
                onFailure(e)
                return@launch
            }
            _state.value = opened.copy(list = reactors, loading = false)
        }
    }

    fun retry() {
        again?.invoke()
    }

    fun dismiss() {
        load?.cancel()
        again = null
        _state.value = ReactorsState()
    }
}

// The sheet shows the name from displayNames.
internal suspend fun PostReactionService.reactorItems(post: FeedPostItem): List<ReactionDisplayItem> =
    listReactors(post, null).map {
        ReactionDisplayItem(odinId = it.odinId.domainName, displayName = it.odinId.domainName, emoji = it.emoji)
    }
