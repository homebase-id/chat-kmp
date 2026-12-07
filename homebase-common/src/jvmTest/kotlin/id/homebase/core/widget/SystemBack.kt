package id.homebase.core.widget

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner

/** The system's Back for a test: [Attach] it in the content, then [press]. */
class SystemBack : NavigationEventInput() {
    fun press() = dispatchOnBackCompleted()

    @Composable
    fun Attach() {
        @Suppress("DEPRECATION")
        val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
        DisposableEffect(dispatcher) {
            dispatcher.addInput(this@SystemBack)
            onDispose { dispatcher.removeInput(this@SystemBack) }
        }
    }
}
