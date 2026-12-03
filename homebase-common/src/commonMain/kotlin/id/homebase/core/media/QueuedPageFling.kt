package id.homebase.core.media

import androidx.compose.foundation.gestures.TargetedFlingBehavior
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** The stock pager's fling threshold. */
val PAGER_FLING_VELOCITY = 400.dp

// Give it to any drag handed to the pager, so it snaps the same. A fling that cuts off another turns one page past where that one was going.
@Composable
fun rememberQueuedPageFling(pager: PagerState): TargetedFlingBehavior {
    val flingVelocity = with(LocalDensity.current) { PAGER_FLING_VELOCITY.toPx() }
    val pages = remember(pager, flingVelocity) { QueuedPages(pager, flingVelocity) }
    LaunchedEffect(pages) {
        snapshotFlow { Pair(pager.currentPage + pager.currentPageOffsetFraction, !pager.isScrollInProgress && pager.currentPageOffsetFraction == 0f) }
            .collect { (at, resting) -> pages.follow(at, resting) }
    }
    return PagerDefaults.flingBehavior(state = pager, pagerSnapDistance = pages)
}

internal class QueuedPages(private val pager: PagerState, private val flingVelocity: Float) : PagerSnapDistance {
    private var cutOffTarget: Int? = null
    private var flungFrom = 0f

    // Resting on a page however it got there (arriving, the arrow keys, a re-pin), or dragged back past where the fling started.
    fun follow(at: Float, resting: Boolean) {
        val target = cutOffTarget ?: return
        if (resting || (at - flungFrom) * (target - flungFrom) < 0f) cutOffTarget = null
    }

    override fun calculateTargetPage(startPage: Int, suggestedTargetPage: Int, velocity: Float, pageSize: Int, pageSpacing: Int): Int {
        if (pager.pageCount == 0) return startPage
        // A hold or a slow drag snaps as the stock pager does.
        if (abs(velocity) < flingVelocity) {
            cutOffTarget = null
            return suggestedTargetPage.coerceIn(startPage - 1, startPage + 1)
        }
        val at = pager.currentPage + pager.currentPageOffsetFraction
        val step = if (velocity > 0) 1 else -1
        val next = (if (step > 0) floor(at) else ceil(at)).toInt() + step
        val target = cutOffTarget?.takeIf { (it - next) * step >= 0 }?.plus(step) ?: next
        flungFrom = at
        return target.coerceIn(0, pager.pageCount - 1).also { cutOffTarget = it }
    }
}
