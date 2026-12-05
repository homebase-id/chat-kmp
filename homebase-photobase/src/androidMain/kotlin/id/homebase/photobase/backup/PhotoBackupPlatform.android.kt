package id.homebase.photobase.backup

import android.os.Process
import id.homebase.api.ActivityProvider
import id.homebase.api.file.FileOperationsProvider
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

actual fun createPhotoBackupPlatform(fileOps: FileOperationsProvider): PhotoBackupPlatform? {
    val context = ActivityProvider.requireApplicationContext()
    return PhotoBackupPlatform(AndroidDeviceChangeSource(context), AndroidBackupDeviceProbe(context), AndroidBackupTriggers(context), backgroundPriority)
}

private val backgroundPriority by lazy {
    Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors()) { work ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            work.run()
        }, "photo-backup").apply { isDaemon = true }
    }.asCoroutineDispatcher()
}
