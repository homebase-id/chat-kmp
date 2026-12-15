package id.homebase.core.media

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun MediaPager(
    pageCount: Int,
    modifier: Modifier = Modifier,
    state: PagerState = rememberPagerState(initialPage = 0) { pageCount },
    orientation: Orientation = Orientation.Horizontal,
    reverseLayout: Boolean = false,
    beyondViewportPageCount: Int = 1,
    userScrollEnabled: Boolean = true,
    pageSpacing: Dp = 24.dp,
    key: ((page: Int) -> Any)? = null,
    // By default a one-page pager, which never flings, skips the queue's watcher.
    flingBehavior: TargetedFlingBehavior = if (state.pageCount > 1) rememberQueuedPageFling(state) else PagerDefaults.flingBehavior(state),
    // Inside another pager: one page is drawn without a pager of its own, which would restart a flight that starts in it.
    // [state] then stays detached, and the pager's own arguments go unused.
    nested: Boolean = false,
    pageContent: @Composable (page: Int) -> Unit,
) {
    if (nested && state.pageCount == 1) {
        Box(modifier.fillMaxSize()) { pageContent(0) }
        return
    }
    // A one-page pager can't move, yet its snap would swallow the fling of a pager around it.
    val canScroll = userScrollEnabled && state.pageCount > 1
    when (orientation) {
        Orientation.Horizontal -> HorizontalPager(
            state = state,
            modifier = modifier.fillMaxSize(),
            beyondViewportPageCount = beyondViewportPageCount,
            userScrollEnabled = canScroll,
            pageSpacing = pageSpacing,
            reverseLayout = reverseLayout,
            flingBehavior = flingBehavior,
            key = key,
            pageContent = { page -> pageContent(page) },
        )
        Orientation.Vertical -> VerticalPager(
            state = state,
            modifier = modifier.fillMaxSize(),
            beyondViewportPageCount = beyondViewportPageCount,
            userScrollEnabled = canScroll,
            pageSpacing = pageSpacing,
            reverseLayout = reverseLayout,
            flingBehavior = flingBehavior,
            key = key,
            pageContent = { page -> pageContent(page) },
        )
    }
}

fun KeyEvent.isPlainKeyDown(): Boolean =
    type == KeyEventType.KeyDown && !isCtrlPressed && !isMetaPressed && !isAltPressed && !isShiftPressed

internal fun KeyEvent.pagerArrowStep(
    layoutDirection: LayoutDirection,
    orientation: Orientation,
    reverseLayout: Boolean,
): Int {
    if (!isPlainKeyDown()) return 0
    val step = when (orientation) {
        Orientation.Horizontal -> when (key) {
            Key.DirectionRight -> 1
            Key.DirectionLeft -> -1
            else -> return 0
        }.let { if (layoutDirection == LayoutDirection.Rtl) -it else it }
        Orientation.Vertical -> when (key) {
            Key.DirectionDown -> 1
            Key.DirectionUp -> -1
            else -> return 0
        }
    }
    return if (reverseLayout) -step else step
}

/** Arrow keys page the [MediaPager] drawn with the same [orientation] and [reverseLayout]: Left/Right, or Up/Down. */
@Composable
fun Modifier.pagerArrowKeys(
    state: PagerState,
    orientation: Orientation = Orientation.Horizontal,
    reverseLayout: Boolean = false,
): Modifier {
    val scope = rememberCoroutineScope()
    val layoutDirection = LocalLayoutDirection.current
    return onKeyEvent { event ->
        val step = event.pagerArrowStep(layoutDirection, orientation, reverseLayout)
        val target = state.targetPage + step
        if (step == 0 || target !in 0 until state.pageCount) return@onKeyEvent false
        scope.launch { state.animateScrollToPage(target) }
        true
    }
}

/**
 * For bars drawn over a [MediaPager] as its sibling: a gesture that starts on them, a bar's surface or
 * a button included, also reaches the pager beneath, so it still swipes and scrolls.
 */
fun Modifier.sharesGesturesWithPagerBelow(): Modifier = this then SharesGesturesElement

private data object SharesGesturesElement : ModifierNodeElement<SharesGesturesNode>() {
    override fun create() = SharesGesturesNode()
    override fun update(node: SharesGesturesNode) = Unit
}

private class SharesGesturesNode : Modifier.Node(), PointerInputModifierNode {
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) = Unit
    override fun onCancelPointerInput() = Unit
    override fun sharePointerInputWithSiblings() = true
}
