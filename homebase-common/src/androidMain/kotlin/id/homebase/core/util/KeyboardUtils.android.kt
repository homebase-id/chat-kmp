package id.homebase.core.util

import android.os.Build
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.platform.LocalView
import androidx.core.view.OnApplyWindowInsetsListener
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

@Composable
actual fun keyboardHeightAsState(): State<Int> {
    val view = LocalView.current
    val keyboardHeight = remember { mutableIntStateOf(0) }

    DisposableEffect(view) {
        val listener = OnApplyWindowInsetsListener { _, insets ->
            val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())
            keyboardHeight.intValue = imeInsets.bottom
            insets
        }
        ViewCompat.setOnApplyWindowInsetsListener(view, listener)
        ViewCompat.requestApplyInsets(view)
        onDispose {
            ViewCompat.setOnApplyWindowInsetsListener(view, null)
        }
    }

    return keyboardHeight
}

// A soft keyboard composes over the InputConnection and emits no key event at all, and
// android.view.KeyEvent carries no composition flag for the hardware-keyboard case.
actual fun KeyEvent.isImeComposing(): Boolean = false

@Composable
actual fun rememberAwaitKeyboardControl(): suspend () -> Unit {
    val view = LocalView.current
    return remember(view) {
        suspend {
            // Android 11's ImeInsetsSourceConsumer keeps a show asked without control pending until the window loses focus.
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.R) view.windowInsetsController?.awaitImeControl()
        }
    }
}

@RequiresApi(Build.VERSION_CODES.R)
internal suspend fun WindowInsetsController.awaitImeControl() {
    val controlled = CompletableDeferred<Unit>()
    val listener = WindowInsetsController.OnControllableInsetsChangedListener { _, typeMask ->
        if (typeMask and WindowInsets.Type.ime() != 0) controlled.complete(Unit)
    }
    // Called back at once with the types the window controls now.
    addOnControllableInsetsChangedListener(listener)
    try {
        // Bounded: in split-screen Android 11 may never hand the app window the keyboard's control.
        withTimeoutOrNull(500) { controlled.await() }
    } finally {
        // Not from inside the callback: that runs in the platform's loop over its listeners.
        removeOnControllableInsetsChangedListener(listener)
    }
}
