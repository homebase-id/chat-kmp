package id.homebase.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * True while any full-screen media viewer is composed. The app shell pads its content for the navigation
 * bar or home indicator, which would leave a strip of its own colour under the viewer's backdrop: while this
 * is true the shell leaves that bottom inset to the viewer. Main thread only.
 */
object ViewerPresence {
    private var viewers = 0
    private val _open = MutableStateFlow(false)
    val open: StateFlow<Boolean> = _open

    @Composable
    fun Hold() {
        DisposableEffect(Unit) {
            viewers++
            _open.value = true
            onDispose {
                viewers--
                _open.value = viewers > 0
            }
        }
    }
}
