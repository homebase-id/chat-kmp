package id.homebase.core.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.areNavigationBarsVisible
import androidx.compose.foundation.layout.areStatusBarsVisible
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import id.homebase.core.util.WindowHoldEffect
import id.homebase.core.util.WindowHolds

private val barHolds = WindowHolds<Int>(
    set = {
        val controller = WindowCompat.getInsetsController(this, decorView)
        val before = controller.systemBarsBehavior
        // Not the transient behaviour: under it Android turns the back gesture off while the bars are hidden.
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        controller.hide(WindowInsetsCompat.Type.systemBars())
        before
    },
    restore = { before ->
        val controller = WindowCompat.getInsetsController(this, decorView)
        controller.show(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = before
    },
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal actual fun PlatformHideSystemBars(hidden: Boolean, onRevealed: () -> Unit) {
    WindowHoldEffect(barHolds, hidden)
    if (hidden) {
        val visible = WindowInsets.areStatusBarsVisible || WindowInsets.areNavigationBarsVisible
        val revealed by rememberUpdatedState(onRevealed)
        // Our own hide reaches the insets some frames late: only bars seen hidden and then visible were pulled out.
        var seenHidden by remember { mutableStateOf(false) }
        LaunchedEffect(visible) { if (!visible) seenHidden = true else if (seenHidden) revealed() }
    }
}
