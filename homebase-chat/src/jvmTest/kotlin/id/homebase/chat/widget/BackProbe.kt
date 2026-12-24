package id.homebase.chat.widget

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner

/** Presses system Back (the desktop window sends Esc the same way) and counts Backs that reach the screen. */
class BackProbe {
    var screenBacks = 0
        private set

    private val input = object : NavigationEventInput() {
        fun press() = dispatchOnBackCompleted()
    }

    fun press() = input.press()

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    @Composable
    fun Install() {
        @Suppress("DEPRECATION")
        val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
        DisposableEffect(dispatcher) {
            dispatcher.addInput(input)
            onDispose { dispatcher.removeInput(input) }
        }
        @Suppress("DEPRECATION")
        androidx.compose.ui.backhandler.BackHandler { screenBacks++ }
    }
}
