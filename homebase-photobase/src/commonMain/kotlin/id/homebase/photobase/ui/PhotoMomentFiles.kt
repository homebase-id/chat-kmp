package id.homebase.photobase.ui

import id.homebase.api.video.playableContentType
import id.homebase.chat.moments.MomentPicks
import id.homebase.chat.moments.MomentSourceGone
import id.homebase.chat.moments.MomentVideoNotConverted
import id.homebase.api.video.isHlsVideo
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.core.util.receivedSaveName
import id.homebase.photobase.gallery.PhotoGalleryItem
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Share as moment's files: each item's original, read from the Photos drive, with its Photos ID as its source hash
 * (UPLOADS.md section 3.8), so the copy into my own library finds it already there.
 */
class PhotoMomentFiles(
    /** Null when the server has no original. */
    private val download: suspend (PhotoGalleryItem) -> String?,
    private val deleteFile: (path: String) -> Unit,
) {
    fun picks(items: List<PhotoGalleryItem>) = MomentPicks(
        contentTypes = items.map { it.payload.playableContentType.orEmpty() },
        afterAttempt = { files -> files.forEach { deleteFile(it.filePath) } },
    ) { read(items) }

    /** The files go to the caller; on a failure none is left behind. Throws [MomentSourceGone] or [MomentVideoNotConverted]. */
    suspend fun read(items: List<PhotoGalleryItem>): List<AttachmentInput> {
        val downloaded = mutableListOf<String>()
        val lock = Mutex()
        val permits = Semaphore(DOWNLOADS_AT_ONCE)
        try {
            return coroutineScope {
                items.map { item ->
                    async {
                        permits.withPermit {
                            // As a save tells them apart: an HLS video that comes back with nothing failed to remux.
                            val path = download(item) ?: throw if (item.payload.isHlsVideo) MomentVideoNotConverted() else MomentSourceGone()
                            // Kept even when a sibling's failure cancels this one, so it's deleted with the rest.
                            withContext(NonCancellable) { lock.withLock { downloaded += path } }
                            item.toAttachment(path)
                        }
                    }
                }.awaitAll()
            }
        } catch (e: Throwable) {
            downloaded.forEach(deleteFile)
            throw e
        }
    }

    private companion object {
        const val DOWNLOADS_AT_ONCE = 3
    }
}

internal fun PhotoGalleryItem.toAttachment(path: String) = AttachmentInput(
    filePath = path,
    contentType = payload.playableContentType.orEmpty(),
    displayName = payload.receivedSaveName(capturedAtMs),
    sourceHash = uniqueId,
)
