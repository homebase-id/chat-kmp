package id.homebase.api.coroutines

import kotlinx.cinterop.autoreleasepool
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import platform.Foundation.NSProcessInfo
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.posix.QOS_CLASS_UTILITY
import kotlin.coroutines.CoroutineContext

actual val backgroundCpuDispatcher: CoroutineDispatcher by lazy {
    UtilityQosDispatcher.limitedParallelism(NSProcessInfo.processInfo.activeProcessorCount.toInt())
}

// GCD adds threads when one blocks; limitedParallelism above keeps it to one per core.
private object UtilityQosDispatcher : CoroutineDispatcher() {
    private val queue = dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u)

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        dispatch_async(queue) { autoreleasepool { block.run() } }
    }
}
