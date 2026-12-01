package id.homebase.core.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Velocity

/**
 * The app's only pull-to-refresh: M3's PullToRefreshBox, except only a touch drag (or an Android pointer pan) pulls it.
 * M3 settles the indicator only on a fling, which a mouse wheel or a PageUp never sends, so their pull would stick.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TouchPullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    state: PullToRefreshState = rememberPullToRefreshState(),
    content: @Composable BoxScope.() -> Unit,
) {
    val guard = remember { NonTouchPullGuard() }
    SideEffect { guard.refreshing = isRefreshing }
    Box(
        modifier
            .pointerInput(guard) {
                awaitPointerEventScope {
                    var pressedAt = Offset.Zero
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.first()
                        when (event.type) {
                            PointerEventType.PanStart -> guard.pullAllowed = true
                            PointerEventType.Scroll -> guard.pullAllowed = false
                            PointerEventType.Press -> {
                                guard.pullAllowed = event.changes.any { it.pressed && it.type != PointerType.Mouse }
                                pressedAt = change.position
                            }
                            // A tap sends no fling, so it has to end the pull window itself.
                            PointerEventType.Release ->
                                if ((change.position - pressedAt).getDistance() < viewConfiguration.touchSlop) {
                                    guard.pullAllowed = false
                                }
                        }
                    }
                }
            }
            .pullToRefresh(isRefreshing = isRefreshing, state = state, onRefresh = onRefresh)
            // Inside pullToRefresh, so it sees the list's leftover scroll first.
            .nestedScroll(guard),
    ) {
        content()
        PullToRefreshDefaults.Indicator(
            modifier = Modifier.align(Alignment.TopCenter),
            isRefreshing = isRefreshing,
            state = state,
        )
    }
}

private class NonTouchPullGuard : NestedScrollConnection {
    var pullAllowed = false
    var refreshing = false

    // While refreshing M3 consumes nothing, so the leftover belongs to the parents.
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (!pullAllowed && !refreshing && source == NestedScrollSource.UserInput && available.y > 0f) {
            Offset(0f, available.y)
        } else {
            Offset.Zero
        }

    // Not on Release or PanEnd: the drag's queued deltas land after those, and the fling comes after the deltas.
    override suspend fun onPreFling(available: Velocity): Velocity {
        pullAllowed = false
        return Velocity.Zero
    }
}
