package id.homebase.core.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Counts the composables that want the system bars (status bar, and on Android the navigation bar)
 * hidden. The bars are hidden while at least one request is held, so two viewers or a pager sharing
 * state never leave them hidden after the last one is gone. Main thread only.
 */
class SystemBarsRegistry {
    private var requests = 0
    private val _hidden = MutableStateFlow(false)
    val hidden: StateFlow<Boolean> = _hidden

    internal fun acquire() {
        requests++
        _hidden.value = true
    }

    internal fun release() {
        requests--
        _hidden.value = requests > 0
    }
}

val SystemBars = SystemBarsRegistry()

/** This platform's part of [HideSystemBars]: hides its bars while [hidden] and restores them after, per the rules listed there. */
@Composable
internal expect fun PlatformHideSystemBars(hidden: Boolean, onRevealed: () -> Unit)

/**
 * Hides the system bars while [hidden] is true and this composable is in the composition; shows them
 * again when [hidden] turns false or the composable leaves, unless another caller still holds a
 * request. [onRevealed] is called when the bars come back while they are hidden (the user pulled them out),
 * so the caller can show its own chrome with them and stop hiding: the bars stay out until [hidden] has
 * turned false and true again.
 *
 * Per platform:
 * - Android: status and navigation bars of the window the caller is in (a dialog's own, else the activity's),
 *   counted per window. The back gesture works while they are hidden. A swipe from the top or bottom edge, and
 *   the start of a back gesture, shows them again, to stay, and calls [onRevealed]; bars that another window
 *   (a sheet, a dialog) brings out while it has the focus don't. The previous bar behaviour is restored.
 * - iOS: status bar and home indicator, applied by the Swift host observing [SystemBarsRegistry.hidden]
 *   of [SystemBars]. The user can't bring them back, so [onRevealed] is never called.
 * - Desktop and web: no system bars, so this only keeps the registry in step.
 */
@Composable
fun HideSystemBars(hidden: Boolean, registry: SystemBarsRegistry = SystemBars, onRevealed: () -> Unit) {
    DisposableEffect(hidden, registry) {
        if (!hidden) return@DisposableEffect onDispose {}
        registry.acquire()
        onDispose { registry.release() }
    }
    PlatformHideSystemBars(hidden, onRevealed)
}

/**
 * The room the system bars and the camera cutout take at each edge, the same whether the bars are showing or hidden,
 * so content inset by it stays where it is when they go. On iOS that is the safe area; zero on desktop and web. If
 * the window is resized while they are hidden, iOS learns the new room only once they are back.
 */
@Composable
expect fun stableSystemBarsPadding(): PaddingValues
