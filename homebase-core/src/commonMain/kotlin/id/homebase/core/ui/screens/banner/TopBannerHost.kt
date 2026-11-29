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
import androidx.compose.ui.Modifier

/** Puts [banner] over a tab root's [content] while [visible]; hosts can nest, and only the topmost banner pads for the status bar. */
@Composable
fun TopBannerHost(visible: Boolean, banner: @Composable (Modifier) -> Unit, content: @Composable () -> Unit) {
    val motion = MaterialTheme.motionScheme
    Column {
        AnimatedVisibility(
            visible = visible,
            enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
            exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
        ) {
            banner(Modifier.windowInsetsPadding(WindowInsets.statusBars))
        }
        Box(
            modifier = Modifier.weight(1f).fillMaxSize().then(
                if (visible) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier
            ),
        ) {
            content()
        }
    }
}
