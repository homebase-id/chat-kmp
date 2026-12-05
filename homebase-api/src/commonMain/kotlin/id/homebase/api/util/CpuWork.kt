package id.homebase.api.util

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** In a coroutine context, CPU-heavy library work runs on [dispatcher] instead of [Dispatchers.Default]: photo backup's way to stay below the UI. */
class CpuWork(val dispatcher: CoroutineDispatcher) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CpuWork>
}

suspend fun cpuDispatcher(): CoroutineDispatcher = currentCoroutineContext()[CpuWork]?.dispatcher ?: Dispatchers.Default
