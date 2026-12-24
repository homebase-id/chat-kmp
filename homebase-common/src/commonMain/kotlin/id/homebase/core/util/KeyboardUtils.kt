package id.homebase.core.util

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager

@Composable
fun keyboardAsState(): State<Boolean> {
    val imeInsets = WindowInsets.ime
    val density = LocalDensity.current

    return remember {
        derivedStateOf {
            imeInsets.getBottom(density) > 0
        }
    }
}

/**
 * The on-screen keyboard height in pixels, 0 while hidden. Updates as the keyboard animates.
 * Always 0 on iOS (the host view controller handles avoidance), desktop and web.
 */
@Composable
expect fun keyboardHeightAsState(): State<Int>

/**
 * True while this key event is part of an IME composition (e.g. picking a candidate) and must not trigger send-on-Enter.
 * Only the browser reports it per key; Android, iOS and desktop always return false.
 */
expect fun KeyEvent.isImeComposing(): Boolean

/**
 * Waits until this window may ask for the soft keyboard; focus a text field after it when it opens straight after a menu
 * or dialog closes. Only Android 11 waits, at most half a second, for the window to get the keyboard's control: asked
 * before that, Android 11 keeps re-showing the keyboard at every later system-bar change. Returns at once on other
 * Android versions, iOS, desktop and web.
 */
@Composable
expect fun rememberAwaitKeyboardControl(): suspend () -> Unit

fun Modifier.dismissKeyboardOnTap(): Modifier = composed {
    val focusManager = LocalFocusManager.current
    this.pointerInput(Unit) {
        val slop = viewConfiguration.touchSlop
        val longPressMs = viewConfiguration.longPressTimeoutMillis
        awaitEachGesture {
            // Initial pass: children's tap/drag handlers consume later, and a consumed tap must still count.
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.type == PointerType.Mouse) return@awaitEachGesture
            withTimeoutOrNull(longPressMs) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull true
                    if (event.changes.size > 1 || (change.position - down.position).getDistance() > slop) {
                        return@withTimeoutOrNull true
                    }
                    if (!change.pressed) {
                        focusManager.clearFocus()
                        return@withTimeoutOrNull true
                    }
                }
            } ?: focusManager.clearFocus()
        }
    }
}
