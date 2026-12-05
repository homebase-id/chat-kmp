package id.homebase.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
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
        val screen = LocalScreenViewers.current
        DisposableEffect(screen) {
            viewers++
            _open.value = true
            screen?.let { it.count++ }
            onDispose {
                viewers--
                _open.value = viewers > 0
                screen?.let { it.count-- }
            }
        }
    }
}

/** The viewers open on one screen: the shell gives that screen the window, its navigation bar hidden. */
class ScreenViewers {
    var count by mutableIntStateOf(0)
        internal set
}

val LocalScreenViewers = staticCompositionLocalOf<ScreenViewers?> { null }
