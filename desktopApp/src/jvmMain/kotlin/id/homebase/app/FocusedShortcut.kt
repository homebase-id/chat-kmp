package id.homebase.app

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.nativeKeyCode
import java.awt.Component
import java.awt.KeyboardFocusManager
import java.awt.event.InputEvent
import java.awt.event.KeyEvent

// Edit menu items send their own shortcut to the focused view, so a click does what the keystroke does.
internal object FocusedShortcut {
    // An unhandled synthetic keystroke can reach the menu accelerator again.
    private var sending = false

    fun send(
        key: Key,
        shift: Boolean = false,
        target: Component? = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner,
    ) {
        if (sending || target == null) return
        sending = true
        try {
            val modifiers = (if (isMacOs) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK) or
                (if (shift) InputEvent.SHIFT_DOWN_MASK else 0)
            target.dispatchEvent(
                KeyEvent(
                    target,
                    KeyEvent.KEY_PRESSED,
                    System.currentTimeMillis(),
                    modifiers,
                    key.nativeKeyCode,
                    KeyEvent.CHAR_UNDEFINED,
                ),
            )
        } finally {
            sending = false
        }
    }
}
