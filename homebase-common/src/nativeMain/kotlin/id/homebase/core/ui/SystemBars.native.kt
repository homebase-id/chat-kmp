package id.homebase.core.ui

import androidx.compose.runtime.Composable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

@Composable
internal actual fun rememberSystemBarsApplier(): (Boolean) -> Unit = {}

object SystemBarsObserver {
    fun observe(onChange: (Boolean) -> Unit): DisposableHandle {
        val job = SystemBars.hidden.onEach(onChange)
            .launchIn(CoroutineScope(SupervisorJob() + Dispatchers.Main))
        return DisposableHandle { job.cancel() }
    }
}
