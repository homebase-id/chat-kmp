package id.homebase.chat.services.convo

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.services.ChatProtocol

/** When the newest message read on any device reached our server, as [files]' conversations say it; null when none was read. */
fun newestReadArrival(files: List<HomebaseFile>): UnixTimeUtc? = files.mapNotNull { it.readArrival() }.maxOrNull()

private fun HomebaseFile.readArrival(): UnixTimeUtc? {
    if (fileMetadata.appData.fileType != ChatProtocol.ConversationFileType) return null
    val saved = fileMetadata.localAppData?.content
        ?.let { runCatching { OdinSystemSerializer.deserialize<ConversationLocalAppDataJson>(it) }.getOrNull() }
    // The read time is by the sender's clock, which may be off.
    val arrived = saved?.lastReadArrivedAt ?: saved?.lastReadTime?.addDays(-1) ?: return null
    // It had arrived when the file was written; a sender's clock far ahead would put the start in the future.
    return minOf(arrived, fileMetadata.updated)
}
