package id.homebase.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModel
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
        TakeWindow()
        DisposableEffect(Unit) {
            viewers++
            _open.value = true
            onDispose {
                viewers--
                _open.value = viewers > 0
            }
        }
    }

    /** Gives the caller's screen the window while composed, without the inset hand-over [Hold] also makes. */
    @Composable
    fun TakeWindow() {
        val screen = LocalScreenViewers.current
        DisposableEffect(screen) {
            screen?.let { it.count++ }
            onDispose { screen?.let { it.count-- } }
        }
    }
}

/** The viewers open on one screen: the shell gives that screen the window, its navigation bar hidden. */
class ScreenViewers : ViewModel() {
    var count by mutableIntStateOf(0)
        internal set

    // Pages come and go as a pager swipes; readers hear only when the screen gains or loses its last viewer.
    val open by derivedStateOf { count > 0 }
}

val LocalScreenViewers = staticCompositionLocalOf<ScreenViewers?> { null }
