package id.homebase.core.util

import android.view.Window
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import java.util.WeakHashMap

/**
 * A window setting several composables can hold at once: the first hold applies it and keeps what [set] returns
 * (the state before), and the last release hands that to [restore], unless a new hold arrives in the same frame.
 */
internal class WindowHolds<T>(private val set: Window.() -> T, private val restore: Window.(T) -> Unit) {
    private class Hold<T>(val before: T) {
        var holders = 0
    }

    // Main thread only: Compose effects are already serialised there.
    private val holds = WeakHashMap<Window, Hold<T>>()

    fun hold(window: Window) {
        holds.getOrPut(window) { Hold(window.set()) }.holders++
    }

    fun release(window: Window) {
        val hold = holds[window] ?: return
        if (--hold.holders > 0) return
        // A pager's pages hand over in one frame, release first: restoring in between would undo the setting for a moment.
        val restoreUnlessHeld = Runnable {
            if (hold.holders == 0 && holds[window] === hold) {
                holds.remove(window)
                window.restore(hold.before)
            }
        }
        // A dismissed dialog's view is detached, and a message posted to it would never run.
        if (window.decorView.isAttachedToWindow) window.decorView.post(restoreUnlessHeld) else restoreUnlessHeld.run()
    }
}

/** Holds [holds] on the window this is composed in (a dialog's own, else the activity's) while [active]. */
@Composable
internal fun <T> WindowHoldEffect(holds: WindowHolds<T>, active: Boolean) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: LocalActivity.current?.window
    DisposableEffect(window, active) {
        if (window != null && active) holds.hold(window)
        onDispose { if (window != null && active) holds.release(window) }
    }
}
