package id.homebase.core.ui

import androidx.compose.runtime.Composable
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import id.homebase.core.util.WindowHoldEffect
import id.homebase.core.util.WindowHolds

private val barHolds = WindowHolds<Int>(
    set = {
        val controller = WindowCompat.getInsetsController(this, decorView)
        val before = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        before
    },
    restore = { before ->
        val controller = WindowCompat.getInsetsController(this, decorView)
        controller.show(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = before
    },
)

@Composable
internal actual fun PlatformHideSystemBars(hidden: Boolean) = WindowHoldEffect(barHolds, hidden)
