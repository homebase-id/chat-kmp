package id.homebase.api.coroutines

import android.os.Process
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

actual val backgroundCpuDispatcher: CoroutineDispatcher by lazy {
    val cores = Runtime.getRuntime().availableProcessors()
    ThreadPoolExecutor(cores, cores, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { work ->
        Thread({
            // A thread that dies here takes its queued work with it; the work still runs, at normal priority.
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            } catch (e: RuntimeException) {
                Logger.w(tag = "backgroundCpuDispatcher", throwable = e) { "couldn't lower the thread's priority" }
            }
            work.run()
        }, "background-cpu").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }.asCoroutineDispatcher()
}
