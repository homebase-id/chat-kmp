package id.homebase.photobase.backup

import id.homebase.api.file.FileOperationsProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import platform.posix.QOS_CLASS_UTILITY
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import kotlin.coroutines.CoroutineContext

actual fun createPhotoBackupPlatform(fileOps: FileOperationsProvider): PhotoBackupPlatform? =
    PhotoBackupPlatform(
        source = IosDeviceChangeSource(fileOps),
        probe = IosBackupDeviceProbe(),
        triggers = IosBackupTriggers(),
        workDispatcher = UtilityQosDispatcher,
        uploader = { BackgroundSessionUploader(it.outbox, it.requests, it.source, it.uploadProvider, it.fileOps, it.wifiOnly) },
        listenForUploadResults = ::listenForBackgroundUploadResults,
    )

// Utility QoS: iOS favours the efficiency cores for it and lets the UI go first.
private object UtilityQosDispatcher : CoroutineDispatcher() {
    private val queue = dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u)

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        dispatch_async(queue) { block.run() }
    }
}
