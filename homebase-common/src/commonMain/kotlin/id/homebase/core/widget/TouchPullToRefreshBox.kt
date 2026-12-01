package id.homebase.core.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput

/**
 * The app's only pull-to-refresh: M3's PullToRefreshBox, except a mouse wheel never pulls it.
 * M3 settles the indicator only on a fling, which a wheel scroll never sends, so a wheel pull stays stuck shown.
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
    val wheelGuard = remember { WheelOverscrollGuard() }
    Box(
        modifier
            .pointerInput(wheelGuard) {
                awaitPointerEventScope {
                    while (true) {
                        when (awaitPointerEvent(PointerEventPass.Initial).type) {
                            PointerEventType.Scroll -> wheelGuard.wheelScrolling = true
                            PointerEventType.Press, PointerEventType.PanStart -> wheelGuard.wheelScrolling = false
                        }
                    }
                }
            }
            .pullToRefresh(isRefreshing = isRefreshing, state = state, onRefresh = onRefresh)
            // Inside pullToRefresh, so it sees the list's leftover scroll first.
            .nestedScroll(wheelGuard),
    ) {
        content()
        PullToRefreshDefaults.Indicator(
            modifier = Modifier.align(Alignment.TopCenter),
            isRefreshing = isRefreshing,
            state = state,
        )
    }
}

/** Swallows the downward overscroll of a wheel scroll at the top, the only scroll pullToRefresh turns into a pull. */
private class WheelOverscrollGuard : NestedScrollConnection {
    var wheelScrolling = false

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (wheelScrolling && available.y > 0f) Offset(0f, available.y) else Offset.Zero
}
