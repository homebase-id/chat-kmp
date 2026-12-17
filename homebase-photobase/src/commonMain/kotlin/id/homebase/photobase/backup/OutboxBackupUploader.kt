package id.homebase.photobase.backup

import id.homebase.upload.UploadOptions
import id.homebase.api.media.MediaMetadataReader
import id.homebase.api.client.drives.upload.TagUntouchedFileOutboxRequest
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.video.VideoCompressionFailedException
import id.homebase.api.client.drives.files.PayloadHashAlgorithm
import co.touchlab.kermit.Logger
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.platform.BackgroundExecutionAssertion
import id.homebase.api.platform.HeldBackgroundExecution
import id.homebase.api.platform.beginBackgroundExecutionAssertion
import id.homebase.api.sync.database.DeviceBackupAsset
import id.homebase.api.sync.database.EnqueueResult
import id.homebase.api.sync.database.OUTBOX_BULK_PRIORITY
import id.homebase.api.sync.database.OUTBOX_BULK_SENDING
import id.homebase.api.sync.database.OutboxSync
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.api.file.SourceUnavailableException
import id.homebase.upload.ContentChangedException
import id.homebase.upload.ContentHashes
import id.homebase.upload.LibraryKind
import id.homebase.upload.MediaUploadSpec
import id.homebase.upload.PreparedUpload
import id.homebase.upload.UploadOutcome
import id.homebase.upload.UploadService
import id.homebase.upload.UploadSource
import id.homebase.upload.UserUploadBuilder
import id.homebase.upload.transcodes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

class BackupEnqueueFailedException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** One Homebase file through the shared Outbox: no optimistic row, 4105 counts as sent. */
class OutboxBackupUploader(
    private val fileOps: FileOperationsProvider,
    private val source: DeviceChangeSource,
    private val hasher: AssetHasher,
    private val requests: BackupRequestBuilder,
    private val outboxSync: OutboxSync,
    private val uploadService: UploadService,
    private val scope: CoroutineScope,
    private val photosDriveId: Uuid = PhotobaseProtocol.DriveAlias,
    private val beginWindow: (name: String, continuedProcessingTitle: String?) -> BackgroundExecutionAssertion = ::beginBackgroundExecutionAssertion,
) : BackupUploader {

    private val metadataReader = MediaMetadataReader(fileOps)

    override suspend fun handOff(row: DeviceBackupAsset, uniqueId: Uuid, transcoding: TranscodeGuard): HandOffResult {
        val mediaType = BackupMediaType.ofCode(row.mediaType)
        val exported = source.export(row.deviceAssetId, mediaType)
        try {
            val handedOff = if (mediaType == BackupMediaType.Video) {
                handOffVideo(row, uniqueId, exported, digestsOf(row).single())
            } else {
                requests.build(row, uniqueId, exported, transcoding) { send(it) }
            }
            if (handedOff == HandOffResult.Queued) heartIfFavorite(uniqueId, exported.facts)
            return handedOff
        } finally {
            exported.deleteTemporaryParts(fileOps)
        }
    }

    /** Untouched files only, so the heart comes with the first backup alone and one taken off in the gallery stays off. */
    suspend fun heartIfFavorite(uniqueId: Uuid, facts: LibraryFacts) {
        if (facts.favorite != true) return
        val request = TagUntouchedFileOutboxRequest(photosDriveId, uniqueId, listOf(PhotobaseProtocol.FavoriteTag))
        val queued = outboxSync.tryEnqueue(request, OUTBOX_BULK_PRIORITY, sendNow = false)
        // The photo is queued already: failing its hand-off now would send it twice.
        if (queued is EnqueueResult.Failed) Logger.e(tag = TAG, throwable = queued.cause) { "no heart queued for $uniqueId" }
    }

    override suspend fun stillSending(rows: Map<DeviceBackupAsset, Uuid>): Set<Uuid> =
        rows.values.filterTo(mutableSetOf()) { outboxSync.pendingUploadType(photosDriveId, it) != null }

    // A plain send() is skipped in a background wake, where the WebSocket never comes up. One forced
    // drain per bulk slot, because a forced drain's own re-entry is a plain send() too.
    override suspend fun kick() {
        repeat(OUTBOX_BULK_SENDING) { outboxSync.send(force = true) }
    }

    /** What [handOff] would queue, for a transport of the platform's own; null when a file changed since it was hashed. */
    suspend fun prepare(spec: MediaUploadSpec): PreparedUpload? {
        // Untitled: a clip's transcode left to open its own window would title it, an iOS 26 system banner per clip.
        val window = if (spec.bundle?.payloads.orEmpty().any { !it.isPreEncrypted && it.transcodes }) beginWindow("backup-prepare", null) else null
        return try {
            timed(BackupStage.Encrypt) {
                if (window == null) uploadService.prepare(spec, scope)
                else withContext(HeldBackgroundExecution(window)) { uploadService.prepare(spec, scope) }
            }
        } catch (_: ContentChangedException) {
            null
        } catch (e: SourceUnavailableException) {
            // Retried: the next attempt exports again, and the export says if the asset is gone.
            throw BackupEnqueueFailedException("a file to send is gone: ${e.path}", e)
        } finally {
            window?.end()
        }
    }

    private suspend fun send(spec: MediaUploadSpec): HandOffResult {
        val prepared = prepare(spec) ?: return HandOffResult.ChangedUnderUs
        return handedOff(timed(BackupStage.Enqueue) { uploadService.queue(prepared) })
    }

    // The source is checked against its hash by a read of its own for a transcode, and by the encrypt pass for an
    // untouched original. Its location goes in the header, as an HLS stream has no place for it.
    private suspend fun handOffVideo(
        row: DeviceBackupAsset,
        uniqueId: Uuid,
        exported: ExportedAsset,
        expectedDigest: ByteArray,
    ): HandOffResult {
        val part = exported.parts.single()
        val options = requests.options()
        if (!options.originalVideo && !hasher.matches(exported, part, expectedDigest)) return HandOffResult.ChangedUnderUs
        val content = PhotoContent.of(metadataReader.video(part.path), exported.facts)
        val metadata = photoMetadata(uniqueId, PhotobaseProtocol.VideoDataType, row.createdAt, content, folder = requests.folderOf(row), fromApp = exported.facts.fromApp)
        return try {
            upload(uniqueId, exported, expectedDigest, metadata, options, untouched = false)
        } catch (e: VideoCompressionFailedException) {
            if (!options.originalVideo) throw e
            // A backup that isn't the original isn't a backup: keep the file even when no copy can be made to play.
            Logger.w(tag = TAG, throwable = e) { "no playable copy for $uniqueId; backing up the original alone" }
            upload(uniqueId, exported, expectedDigest, metadata, options.copy(originalVideo = false), untouched = true)
        }
    }

    private suspend fun upload(
        uniqueId: Uuid,
        exported: ExportedAsset,
        expectedDigest: ByteArray,
        metadata: UploadFileMetadata,
        options: UploadOptions,
        untouched: Boolean,
    ): HandOffResult {
        val part = exported.parts.single()
        val bundle = UserUploadBuilder.build(
            listOf(UploadSource(part.path, part.contentType, pickedName = exported.fileName, libraryKind = LibraryKind.VIDEO, untouched = untouched)),
            options,
            fileOps,
        ) { PhotobaseProtocol.VideoPayloadKey }
        val expected = if (untouched || options.originalVideo) mapOf(PhotobaseProtocol.VideoPayloadKey to expectedDigest) else emptyMap()
        return send(photoSpec(photosDriveId, uniqueId, bundle, metadata, ContentHashes(PayloadHashAlgorithm.Blake3, expected)))
    }

    private fun handedOff(outcome: UploadOutcome): HandOffResult = when (outcome) {
        is UploadOutcome.Enqueued, is UploadOutcome.AlreadyQueued -> HandOffResult.Queued
        is UploadOutcome.SourceMissing -> throw BackupEnqueueFailedException("a staged file is gone: ${outcome.missingPaths.joinToString()}")
        UploadOutcome.WouldStrandCreate -> throw BackupEnqueueFailedException("refused by the Outbox")
        is UploadOutcome.Failed -> throw BackupEnqueueFailedException("enqueue failed: ${outcome.cause.message}", outcome.cause)
    }

    private companion object {
        const val TAG = "PhotoBackup"
    }
}
