package id.homebase.core.ui.screens.banner

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

@Composable
fun TopBannerHost(visible: Boolean, banner: @Composable (Modifier) -> Unit, content: @Composable () -> Unit) =
    TopBannerHost(value = Unit.takeIf { visible }, banner = { _, modifier -> banner(modifier) }, content = content)

/** Puts [banner] for [value] over a tab root's [content] while [value] isn't null; hosts nest, and only the topmost banner pads for the status bar. */
@Composable
fun <T : Any> TopBannerHost(value: T?, banner: @Composable (T, Modifier) -> Unit, content: @Composable () -> Unit) {
    val motion = MaterialTheme.motionScheme
    // The last value stays drawn while the banner animates out.
    val last = remember { mutableStateOf(value) }
    if (value != null) SideEffect { last.value = value }
    val shown = value ?: last.value
    val visibility = remember { MutableTransitionState(value != null) }.apply { targetState = value != null }
    // Until the exit ends: the banner pads for the status bar that long, so the content mustn't pad again.
    val bannerOnScreen = visibility.currentState || visibility.targetState
    Column {
        AnimatedVisibility(
            visibleState = visibility,
            enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
            exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
        ) {
            // Not statusBarsPadding(): outside Android it consumes into a legacy modifier-local
            // channel the screens' TopAppBars cannot see, so they would re-pad the top inset.
            shown?.let { banner(it, Modifier.windowInsetsPadding(WindowInsets.statusBars)) }
        }
        Box(
            modifier = Modifier.weight(1f).fillMaxSize().then(
                if (bannerOnScreen) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier
            ),
        ) {
            content()
        }
    }
}
