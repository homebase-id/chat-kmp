package id.homebase.api.coroutines

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * CPU work that must not slow the UI, like photo backup, even when the user started it. Runs below the UI's
 * priority so the UI keeps the fast cores and the phone stays cooler, on at most one thread per core, and never
 * on the main thread.
 *
 * - iOS: utility QoS. Android: background thread priority. Desktop and web: `Dispatchers.Default`.
 */
expect val backgroundCpuDispatcher: CoroutineDispatcher

/** In a coroutine context, library CPU work runs on [dispatcher] instead of [Dispatchers.Default]. */
class CpuWork(val dispatcher: CoroutineDispatcher) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CpuWork>
}

suspend fun cpuDispatcher(): CoroutineDispatcher = currentCoroutineContext()[CpuWork]?.dispatcher ?: Dispatchers.Default
