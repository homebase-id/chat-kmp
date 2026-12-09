package id.homebase.chat.conversationlist

import id.homebase.api.file.deleteWebFile
import id.homebase.api.file.writeWebFileBytes
import id.homebase.core.clipboard.platformFileFromPath
import io.github.vinceglb.filekit.PlatformFile

actual fun newRecordingPath(fileName: String): String = "/recordings/$fileName"

actual suspend fun writeWaveformCacheFile(fileName: String, bytes: ByteArray): PlatformFile {
    val path = "/waveforms/$fileName"
    writeWebFileBytes(path, bytes)
    return platformFileFromPath(path)
}

actual suspend fun deleteRecording(path: String) = deleteWebFile(path)
