package id.homebase.core.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

// Lives here, not in homebase-common: the iOS framework exports that module's classes without their members.
object SystemBarsObserver {
    fun track(onChange: (Boolean) -> Unit): () -> Unit {
        val job = SystemBars.hidden.onEach(onChange)
            .launchIn(CoroutineScope(SupervisorJob() + Dispatchers.Main))
        return { job.cancel() }
    }
}
