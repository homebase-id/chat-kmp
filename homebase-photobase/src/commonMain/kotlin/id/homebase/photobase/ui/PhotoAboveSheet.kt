package id.homebase.photobase.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Density
import id.homebase.core.widget.AdaptiveSheetEdge
import kotlin.math.min
import kotlinx.coroutines.flow.first

@Stable
internal class PhotoAboveSheet(private val edge: AdaptiveSheetEdge) {
    /** Negative: the finger's rise, until the sheet takes over. */
    val lift = Animatable(0f)
    private var windowTop by mutableFloatStateOf(0f)
    private var height by mutableFloatStateOf(0f)

    private fun sheetTop(): Float? = edge.top?.minus(windowTop)

    /** A sheet that leaves no room shrinks the photo to nothing. */
    fun Modifier.fitAbove(aspect: Float?, barsHeight: Density.() -> Float): Modifier =
        onPlaced {
            windowTop = it.positionInWindow().y
            height = it.size.height.toFloat()
        }.graphicsLayer {
            if (size.height <= 0f) return@graphicsLayer
            val foot = min(size.height + lift.value, sheetTop() ?: size.height)
            val fit = fitAbove(size, foot, barsHeight(), aspect)
            scaleX = fit.scale
            scaleY = fit.scale
            translationY = fit.translationY
        }

    /**
     * After a swipe, [lift] holds until the sheet's edge passes it, so the photo never drops back first. It settles instead
     * when [infoShown] turns false, the sheet is a dialog, or the sheet comes to rest below a long drag.
     */
    suspend fun handOver(settle: AnimationSpec<Float>, infoShown: () -> Boolean) {
        val passed = snapshotFlow {
            val top = sheetTop()
            when {
                top != null && top <= height + lift.value -> true
                !infoShown() || edge.isDialog || edge.isSettledOpen -> false
                else -> null
            }
        }.first { it != null }
        if (passed == true) lift.snapTo(0f) else lift.animateTo(0f, settle)
    }
}

internal data class PageFit(val scale: Float, val translationY: Float)

/** A [page] scaled about its centre and moved so its photo of [aspect] sits centred between [bars] and [foot]. */
internal fun fitAbove(page: Size, foot: Float, bars: Float, aspect: Float?): PageFit {
    val bottom = foot.coerceAtMost(page.height)
    // Eases in from the screen's top, or the first pixel of a drag would jump the photo below the bars.
    val top = min(bars, page.height - bottom)
    val photoHeight = aspect?.let { min(page.height, page.width / it) } ?: page.height
    val scale = ((bottom - top).coerceAtLeast(0f) / photoHeight).coerceAtMost(1f)
    return PageFit(scale, (top + bottom - page.height) / 2)
}
