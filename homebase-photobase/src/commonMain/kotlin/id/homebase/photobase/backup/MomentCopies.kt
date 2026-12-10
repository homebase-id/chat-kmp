package id.homebase.photobase.backup

import id.homebase.api.client.drives.upload.TagUntouchedFileOutboxRequest
import id.homebase.api.file.AppCacheDirs
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.scratchDir
import id.homebase.api.image.MediaQuality
import id.homebase.api.sync.database.EnqueueResult
import id.homebase.api.sync.database.OUTBOX_BULK_PRIORITY
import id.homebase.api.sync.database.OutboxSync
import id.homebase.chat.moments.MomentCopyItem
import id.homebase.chat.moments.MomentCopyOutcome
import id.homebase.chat.moments.MomentPhotoLibrary
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.photobase.RecordGoneException
import id.homebase.photobase.gallery.PhotoAlbums
import id.homebase.upload.UploadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlin.uuid.Uuid

class MomentCopyFailedException(message: String) : Exception(message)

/**
 * Moments from chat into Photos (PHOTOS_SYNC.md section 3.6): each received photo or video sent as a dropped file is,
 * at Original and status 20, keyed by the bytes received, or the photo already there tagged instead.
 */
class MomentCopies(
    private val fileOps: FileOperationsProvider,
    override val setUp: Flow<Boolean>,
    private val ready: suspend () -> Boolean,
    private val dedupe: BackupDedupe,
    private val albums: PhotoAlbums,
    private val outboxSync: OutboxSync,
    private val uploadService: UploadService,
    private val scope: CoroutineScope,
) : MomentPhotoLibrary {
    override suspend fun isReady(): Boolean = ready()

    override suspend fun albumNames(): Map<Uuid, String> = albums.names()

    // One deleted elsewhere stays gone.
    override suspend fun rename(albumId: Uuid, name: String) {
        try {
            albums.rename(albumId, name)
        } catch (_: RecordGoneException) {
        }
    }

    override suspend fun send() {
        outboxSync.send()
    }

    override suspend fun copy(item: MomentCopyItem): MomentCopyOutcome {
        item.sourceHash?.let { hash ->
            if (hash in dedupe.existing(listOf(hash)).has) return tagged(hash, item, MomentCopyOutcome.Tagged)
        }
        val path = "${fileOps.scratchDir(AppCacheDirs.DOWNLOADS)}/${Uuid.random().toString().take(8)}_moment"
        try {
            if (!item.write(path)) throw MomentCopyFailedException("couldn't download ${item.fileName}")
            val file = DroppedFile(path, item.fileName, folder = null, modifiedAtMs = item.sentAtMs, sizeBytes = fileOps.getFileSize(path))
            val facts = LibraryFacts(fromApp = true, sourceHash = item.sourceHash)
            return when (val dropped = dropOne(file, facts, { FULL_QUALITY }, fileOps, dedupe, outboxSync, uploadService, scope)) {
                OneDrop.NotMedia, OneDrop.DeletedForGood -> MomentCopyOutcome.Skipped
                is OneDrop.AlreadyThere -> tagged(dropped.uniqueId, item, MomentCopyOutcome.Tagged)
                is OneDrop.Queued -> tagged(dropped.uniqueId, item, MomentCopyOutcome.Copied)
                OneDrop.ChangedWhileAdding -> throw MomentCopyFailedException("${item.fileName} changed while it was sent")
            }
        } finally {
            runCatching { fileOps.deleteTempFile(path) }
        }
    }

    // The album's record first: a tag no album names shows nowhere.
    private suspend fun tagged(uniqueId: Uuid, item: MomentCopyItem, outcome: MomentCopyOutcome): MomentCopyOutcome {
        albums.name(item.albumId, item.albumName)
        val request = TagUntouchedFileOutboxRequest(PhotobaseProtocol.DriveAlias, uniqueId, listOf(item.albumId), onlyIfUntouched = false)
        val queued = outboxSync.tryEnqueue(request, OUTBOX_BULK_PRIORITY, sendNow = false)
        if (queued is EnqueueResult.Failed) throw MomentCopyFailedException("no album tag queued for $uniqueId: ${queued.cause.message}")
        return outcome
    }

    private companion object {
        // The picture as it was sent: never re-encoded, whatever the backup's own settings.
        val FULL_QUALITY = BackupSettings(photoQuality = MediaQuality.ORIGINAL, videoQuality = MediaQuality.ORIGINAL)
    }
}
