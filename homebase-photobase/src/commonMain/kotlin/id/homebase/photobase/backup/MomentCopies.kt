package id.homebase.photobase.backup

import id.homebase.api.client.drives.upload.TagFileOutboxRequest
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
import id.homebase.photobase.PhotobaseRecord
import id.homebase.photobase.gallery.nameMomentsAlbum
import id.homebase.upload.UploadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val record: PhotobaseRecord,
    private val localAlbums: suspend () -> Map<Uuid, String>,
    private val outboxSync: OutboxSync,
    private val uploadService: UploadService,
    private val scope: CoroutineScope,
) : MomentPhotoLibrary {
    // The albums this process has named already, so each copy doesn't read its album's record again.
    private val named = mutableMapOf<Uuid, String>()
    private val namedLock = Mutex()

    override suspend fun isReady(): Boolean = ready()

    override suspend fun albumNames(): Map<Uuid, String> = localAlbums()

    override suspend fun rename(albumId: Uuid, name: String) {
        record.nameMomentsAlbum(albumId, name, create = false)
        namedLock.withLock { named[albumId] = name }
    }

    override suspend fun copy(item: MomentCopyItem): MomentCopyOutcome {
        item.sourceHash?.let { hash ->
            if (hash in dedupe.existing(listOf(hash)).has) return tagged(hash, item)
        }
        val path = "${fileOps.scratchDir(AppCacheDirs.DOWNLOADS)}/${Uuid.random().toString().take(8)}_moment"
        try {
            if (!item.write(path)) throw MomentCopyFailedException("couldn't download ${item.fileName}")
            val file = DroppedFile(path, item.fileName, folder = null, modifiedAtMs = item.sentAtMs, sizeBytes = fileOps.getFileSize(path))
            val media = mediaOf(file, fileOps) ?: return MomentCopyOutcome.Skipped
            val source = MomentSource(file, media, LibraryFacts(fromApp = true, sourceHash = item.sourceHash))
            val hasher = AssetHasher(HashedExports(source, fileOps), fileOps)
            val hashed = HashedAsset(listOf(hasher.digest(path)), file.sizeBytes)
            val id = hashed.uniqueId
            val onServer = dedupe.existing(listOf(id))
            if (id in onServer.deletedForGood) return MomentCopyOutcome.Skipped
            if (id in onServer.has) return tagged(id, item)
            val requests = BackupRequestBuilder(fileOps, hasher, settings = { FULL_QUALITY })
            val uploader = OutboxBackupUploader(fileOps, source, hasher, requests, outboxSync, uploadService, scope)
            if (uploader.handOff(oneAttemptRow(file, media, hashed), id, Unguarded) != HandOffResult.Queued) {
                throw MomentCopyFailedException("${item.fileName} changed while it was sent")
            }
            tag(id, item)
            outboxSync.send()
            return MomentCopyOutcome.Copied
        } finally {
            runCatching { fileOps.deleteTempFile(path) }
        }
    }

    private suspend fun nameAlbum(id: Uuid, name: String) = namedLock.withLock {
        if (named[id] == name) return@withLock
        record.nameMomentsAlbum(id, name, create = true)
        named[id] = name
    }

    private suspend fun tagged(uniqueId: Uuid, item: MomentCopyItem): MomentCopyOutcome {
        tag(uniqueId, item)
        outboxSync.send()
        return MomentCopyOutcome.Tagged
    }

    // The album's record first: a tag no album names shows nowhere.
    private suspend fun tag(uniqueId: Uuid, item: MomentCopyItem) {
        nameAlbum(item.albumId, item.albumName)
        val queued = outboxSync.tryEnqueue(TagFileOutboxRequest(PhotobaseProtocol.DriveAlias, uniqueId, item.albumId), OUTBOX_BULK_PRIORITY, sendNow = false)
        if (queued is EnqueueResult.Failed) throw MomentCopyFailedException("no album tag queued for $uniqueId: ${queued.cause.message}")
    }

    /** The one received file, read in place. */
    private class MomentSource(private val file: DroppedFile, private val media: DroppedMedia, private val facts: LibraryFacts) : DeviceChangeSource {
        override suspend fun changes(checkpoint: Map<String, String>, albumIds: Set<String>, wantListing: Boolean) =
            DeviceChanges(emptyList(), emptyList(), checkpoint, null)

        override suspend fun export(assetId: String, mediaType: BackupMediaType): ExportedAsset {
            if (assetId != file.path) throw AssetPermanentlyUnavailableException("not this moment")
            return ExportedAsset(listOf(ExportedPart(ExportedPartRole.Primary, file.path, media.contentType, isTemporary = false)), file.name, facts = facts)
        }

        override suspend fun albums(): List<DeviceAlbum> = emptyList()
    }

    private companion object {
        // The picture as it was sent: never re-encoded, whatever the backup's own settings.
        val FULL_QUALITY = BackupSettings(photoQuality = MediaQuality.ORIGINAL, videoQuality = MediaQuality.ORIGINAL)
    }
}
