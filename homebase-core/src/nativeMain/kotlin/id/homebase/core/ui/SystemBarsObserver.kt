package id.homebase.core.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/** Swift's side of [HideSystemBars]: [onChange] gets every change of [SystemBars]`.hidden`; call the result to stop. */
fun observeSystemBars(onChange: (Boolean) -> Unit): () -> Unit {
    val job = SystemBars.hidden.onEach(onChange)
        .launchIn(CoroutineScope(SupervisorJob() + Dispatchers.Main))
    return { job.cancel() }
}
