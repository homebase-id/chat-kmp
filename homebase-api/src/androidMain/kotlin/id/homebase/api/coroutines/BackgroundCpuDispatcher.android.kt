package id.homebase.api.coroutines

import android.os.Process
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

actual val backgroundCpuDispatcher: CoroutineDispatcher by lazy {
    val cores = Runtime.getRuntime().availableProcessors()
    ThreadPoolExecutor(cores, cores, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { work ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            work.run()
        }, "background-cpu").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }.asCoroutineDispatcher()
}
