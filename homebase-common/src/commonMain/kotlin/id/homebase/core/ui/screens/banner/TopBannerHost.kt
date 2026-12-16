package id.homebase.core.ui.screens.banner

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection

@Composable
fun TopBannerHost(visible: Boolean, banner: @Composable (Modifier) -> Unit, content: @Composable () -> Unit) =
    TopBannerHost(value = Unit.takeIf { visible }, banner = { _, modifier -> banner(modifier) }, content = content)

/** Puts [banner] for [value] over a tab root's [content] while [value] isn't null; hosts nest, each banner padding for the part of the status bar the ones above it don't cover. */
@Composable
fun <T : Any> TopBannerHost(value: T?, banner: @Composable (T, Modifier) -> Unit, content: @Composable () -> Unit) {
    val motion = MaterialTheme.motionScheme
    // The last value stays drawn while the banner animates out.
    val last = remember { mutableStateOf(value) }
    if (value != null) SideEffect { last.value = value }
    val shown = value ?: last.value
    // The content gives up as much of the top inset as the banner covers in this frame, so nothing jumps while it
    // animates: the banner sets it while measured, and the weighted content is measured after it in the same pass.
    val bannerHeight = remember { mutableIntStateOf(0) }
    val coveredByBanner = remember(bannerHeight) { TopInset(bannerHeight) }
    Column {
        AnimatedVisibility(
            visible = value != null,
            modifier = Modifier.layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                bannerHeight.intValue = placeable.height
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            },
            enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
            exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
        ) {
            // Not statusBarsPadding(): outside Android it consumes into a legacy modifier-local
            // channel the screens' TopAppBars cannot see, so they would re-pad the top inset.
            shown?.let { banner(it, Modifier.windowInsetsPadding(WindowInsets.statusBars)) }
        }
        Box(
            modifier = Modifier.weight(1f).fillMaxSize().consumeWindowInsets(coveredByBanner),
        ) {
            content()
        }
    }
}

private class TopInset(private val height: IntState) : WindowInsets {
    override fun getLeft(density: Density, layoutDirection: LayoutDirection) = 0
    override fun getTop(density: Density) = height.intValue
    override fun getRight(density: Density, layoutDirection: LayoutDirection) = 0
    override fun getBottom(density: Density) = 0
}
