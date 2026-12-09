package id.homebase.chat.conversationlist

import id.homebase.api.file.AppCacheDirs
import id.homebase.api.file.JvmFileSystemUtil
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.delete
import io.github.vinceglb.filekit.filesDir
import io.github.vinceglb.filekit.write

actual fun newRecordingPath(fileName: String): String =
    PlatformFile(FileKit.filesDir, fileName).toString()

actual suspend fun writeWaveformCacheFile(fileName: String, bytes: ByteArray): PlatformFile =
    PlatformFile("${AppCacheDirs.scratchDir(JvmFileSystemUtil.getCacheDirectory().absolutePath, AppCacheDirs.AUDIO)}/$fileName").also { it.write(bytes) }

actual suspend fun deleteRecording(path: String) = PlatformFile(path).delete(mustExist = false)
