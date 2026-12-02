package id.homebase.core.ui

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

@Composable
internal expect fun rememberSystemBarsApplier(): (hidden: () -> Boolean) -> Unit

/**
 * Hides the system bars while [hidden] is true and this composable is in the composition; shows them
 * again when [hidden] turns false or the composable leaves, unless another caller still holds a
 * request. Transient bars revealed by an edge swipe go away on their own.
 *
 * Per platform:
 * - Android: status and navigation bars, swipe from the edge shows them transiently.
 * - iOS: status bar and home indicator, applied by the Swift host observing [SystemBarsRegistry.hidden]
 *   of [SystemBars].
 * - Desktop and web: no system bars, so this only keeps the registry in step.
 */
@Composable
fun HideSystemBars(hidden: Boolean, registry: SystemBarsRegistry = SystemBars) {
    val apply = rememberSystemBarsApplier()
    DisposableEffect(hidden, registry) {
        if (!hidden) return@DisposableEffect onDispose {}
        registry.acquire()
        apply { registry.hidden.value }
        onDispose {
            registry.release()
            apply { registry.hidden.value }
        }
    }
}
