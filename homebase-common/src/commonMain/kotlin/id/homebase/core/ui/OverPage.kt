package id.homebase.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Whether something is open over the page that must be seen, such as a menu. On web the browser's `<video>` lies over
 * all the app draws, and makes way while it is. Main thread only.
 */
object OverPage {
    private var open by mutableIntStateOf(0)
    val isOpen: Boolean get() = open > 0

    /** By what opens, for as long as it does. */
    @Composable
    fun Hold() {
        DisposableEffect(Unit) {
            open++
            onDispose { open-- }
        }
    }
}
