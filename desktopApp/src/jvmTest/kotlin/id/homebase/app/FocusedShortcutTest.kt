package id.homebase.app

import androidx.compose.ui.input.key.Key
import java.awt.Component
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals

class FocusedShortcutTest {
    private class Recorder(val onKey: (KeyEvent) -> Unit = {}) : Component() {
        val received = mutableListOf<KeyEvent>()

        init {
            enableEvents(java.awt.AWTEvent.KEY_EVENT_MASK)
        }

        // The focus manager drops key events for a component that couldn't hold focus.
        override fun isShowing() = true
        override fun isDisplayable() = true

        override fun processKeyEvent(e: KeyEvent) {
            received += e
            onKey(e)
        }
    }

    private val menuModifier = if (isMacOs) InputEvent.META_DOWN_MASK else InputEvent.CTRL_DOWN_MASK

    @Test
    fun theFocusedViewReceivesTheShortcutKeystroke() {
        val target = Recorder()

        FocusedShortcut.send(Key.V, shift = true, target = target)

        val event = target.received.single()
        assertEquals(KeyEvent.KEY_PRESSED, event.id)
        assertEquals(KeyEvent.VK_V, event.keyCode)
        assertEquals(menuModifier or InputEvent.SHIFT_DOWN_MASK, event.modifiersEx)
    }

    @Test
    fun aKeystrokeThatComesBackToTheMenuIsNotSentAgain() {
        lateinit var target: Recorder
        target = Recorder { FocusedShortcut.send(Key.C, target = target) }

        FocusedShortcut.send(Key.C, target = target)

        assertEquals(1, target.received.size)
        assertEquals(menuModifier, target.received.single().modifiersEx)
    }
}
