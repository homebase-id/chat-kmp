package id.homebase.photobase.backup

import co.touchlab.kermit.Logger
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.contentTypeOfFile
import id.homebase.api.file.detectContentTypeFromExtensionOrHint
import id.homebase.api.file.isUntyped
import id.homebase.api.file.videoContentTypeOfFile
import id.homebase.api.sync.database.DeviceBackupAsset
import id.homebase.api.sync.database.OutboxSync
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.upload.UploadService
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

/** A file dropped onto the gallery, or found in a dropped folder. [folder] is its directory's own name, as Android's library names one. */
data class DroppedFile(val path: String, val name: String, val folder: String?, val modifiedAtMs: Long, val sizeBytes: Long)

/** What a drop held, its folders walked; [unreadable] entries couldn't be listed or read. */
data class DroppedFiles(val files: List<DroppedFile>, val unreadable: Int = 0)

fun interface DroppedFileReader {
    suspend fun read(dropped: List<PlatformFile>): DroppedFiles
}

/** Null where nothing with a path on disk can be dropped onto the gallery: Android and iOS have no drag source, and a browser gives no path. */
expect fun droppedFileReader(): DroppedFileReader?

/** [total] is null while the drop is still being read and checked against the drive. */
data class PhotoDropProgress(val sent: Int = 0, val total: Int? = null)

sealed interface PhotoDropOutcome {
    /** Known before anything was read or sent. */
    data class Blocked(val reason: BackupPauseReason) : PhotoDropOutcome

    /** Stopped before anything was sent, in [reason]'s words: the drop couldn't be read, or the drive asked. */
    data class Failed(val reason: String) : PhotoDropOutcome

    data class Done(
        val added: Int,
        val alreadyThere: Int,
        /** Deleted from Photos for good before: the phone's backup doesn't send these again either. */
        val deletedBefore: Int,
        val notMedia: Int,
        val failed: Int,
        /** The first failure's own words, for the user to act on. */
        val failure: String?,
    ) : PhotoDropOutcome
}

/**
 * Files dropped onto the gallery, sent as the phone's backup sends a photo: hashed for the same `uniqueId`, checked
 * against the drive, and handed to the Outbox through [OutboxBackupUploader], so the upload outlives the screen.
 * One drop at a time; [progress] is null when none is going.
 */
class PhotoDrops(
    private val reader: DroppedFileReader?,
    private val fileOps: FileOperationsProvider,
    private val settings: () -> BackupSettings,
    private val dedupe: BackupDedupe,
    private val drive: BackupDrive,
    private val isStorageFull: suspend () -> Boolean,
    private val outboxSync: OutboxSync,
    private val uploadService: UploadService,
    private val eventBus: EventBus,
    private val scope: CoroutineScope,
    private val photosDriveId: Uuid = PhotobaseProtocol.DriveAlias,
) {
    val isSupported: Boolean get() = reader != null

    private val _progress = MutableStateFlow<PhotoDropProgress?>(null)
    val progress: StateFlow<PhotoDropProgress?> = _progress.asStateFlow()

    // Kept until the gallery takes it: a drop that ends while the screen is away is told when it's back.
    private val _outcomes = Channel<PhotoDropOutcome>(Channel.BUFFERED)
    val outcomes: Flow<PhotoDropOutcome> = _outcomes.receiveAsFlow()

    /** False, doing nothing, while another drop is going. */
    fun drop(dropped: List<PlatformFile>): Boolean {
        val reader = reader ?: return false
        if (!_progress.compareAndSet(null, PhotoDropProgress())) return false
        scope.launch {
            val outcome = try {
                add(reader.read(dropped))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "drop of ${dropped.size} failed" }
                PhotoDropOutcome.Failed(e.message ?: e.toString())
            } finally {
                _progress.value = null
            }
            _outcomes.send(outcome)
        }
        return true
    }

    internal suspend fun add(dropped: DroppedFiles): PhotoDropOutcome {
        drive.notReadyNow()?.let { return PhotoDropOutcome.Blocked(it) }
        if (isStorageFull()) return PhotoDropOutcome.Blocked(BackupPauseReason.StorageFull)
        if (!outboxSync.isCurrentlyOnline()) return PhotoDropOutcome.Blocked(BackupPauseReason.NoNetwork)

        val failures = mutableListOf<String>()
        var notMedia = 0
        val items = mutableListOf<DroppedItem>()
        val exports = DroppedSource()
        val hasher = AssetHasher(HashedExports(exports, fileOps), fileOps)
        for (file in dropped.files) {
            val media = mediaOf(file, fileOps)
            if (media == null) {
                notMedia++
                continue
            }
            try {
                items += DroppedItem(file, media, HashedAsset(listOf(hasher.digest(file.path))))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "couldn't read ${file.path}" }
                failures += e.message ?: file.name
            }
        }

        val unique = items.distinctBy { it.hashed.uniqueId }
        val onServer = unique.chunked(DEDUPE_BATCH).fold(OnServer(emptySet())) { found, batch ->
            val more = dedupe.existing(batch.map { it.hashed.uniqueId })
            OnServer(found.has + more.has, found.deletedForGood + more.deletedForGood)
        }
        val toSend = unique.filter { it.hashed.uniqueId !in onServer.has && it.hashed.uniqueId !in onServer.deletedForGood }
        exports.files = toSend.associateBy { it.file.path }
        val requests = BackupRequestBuilder(fileOps, hasher, settings, photosDriveId)
        val uploader = OutboxBackupUploader(fileOps, exports, hasher, requests, outboxSync, uploadService, scope, photosDriveId)
        val sent = send(toSend, uploader, failures)
        return PhotoDropOutcome.Done(
            added = sent,
            alreadyThere = items.size - unique.size + unique.count { it.hashed.uniqueId in onServer.has },
            deletedBefore = unique.count { it.hashed.uniqueId in onServer.deletedForGood },
            notMedia = notMedia,
            failed = failures.size + dropped.unreadable,
            failure = failures.firstOrNull(),
        )
    }

    /** Hands [items] off a few at a time, as each would sit on disk encrypted, and waits for the Outbox's verdicts. */
    private suspend fun send(items: List<DroppedItem>, uploader: OutboxBackupUploader, failures: MutableList<String>): Int = coroutineScope {
        _progress.value = PhotoDropProgress(0, items.size)
        val waiting = MutableStateFlow<Set<Uuid>>(emptySet())
        val dropped = MutableStateFlow<List<String>>(emptyList())
        val sent = MutableStateFlow(0)
        // Listening before the first hand-off: a small photo's verdict can beat its hand-off's return.
        val verdicts = launch(start = CoroutineStart.UNDISPATCHED) {
            eventBus.events.collect { event ->
                val settled = when (event) {
                    is BackendEvent.OutboxEvent.ItemCompleted -> event.takeIf { it.driveId == photosDriveId }?.uniqueId?.also { id ->
                        if (id in waiting.value) sent.update { it + 1 }
                    }
                    is BackendEvent.OutboxEvent.OutboxItemDropped -> event.takeIf { it.driveId == photosDriveId }?.uniqueId?.also { id ->
                        if (id in waiting.value) {
                            Logger.w(tag = TAG) { "Outbox dropped $id: ${event.reason}" }
                            dropped.update { it + (event.reason ?: "dropped by the Outbox") }
                        }
                    }
                    else -> null
                } ?: return@collect
                waiting.update { it - settled }
                _progress.value = PhotoDropProgress(sent.value, items.size)
            }
        }
        for (item in items) {
            waiting.first { it.size < MAX_OUTBOX_HANDED_OFF }
            val id = item.hashed.uniqueId
            waiting.update { it + id }
            val handedOff = try {
                uploader.handOff(item.row(), id, Unguarded)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "couldn't hand off ${item.file.path}" }
                failures += e.message ?: item.file.name
                null
            }
            if (handedOff != HandOffResult.Queued) {
                if (handedOff == HandOffResult.ChangedUnderUs) failures += "${item.file.name} changed while it was being added"
                waiting.update { it - id }
            }
            outboxSync.send()
        }
        waiting.first { it.isEmpty() }
        verdicts.cancel()
        failures += dropped.value
        sent.value
    }

    private class DroppedItem(val file: DroppedFile, val media: DroppedMedia, val hashed: HashedAsset) {
        // A drop is its one attempt: a clip that won't transcode costs the motion now, never the photo.
        fun row() = DeviceBackupAsset(
            deviceAssetId = file.path,
            albumIds = "",
            mediaType = media.type.code,
            createdAt = file.modifiedAtMs,
            modifiedAt = file.modifiedAtMs,
            size = file.sizeBytes,
            contentHash = hashed.contentHash,
            uniqueId = hashed.uniqueId.toString(),
            state = BackupState.Hashed.code,
            attempts = (BackupLedger.MAX_ATTEMPTS - 1).toLong(),
            lastError = null,
            nextAttemptAt = 0,
            uploadTaskId = null,
        )
    }

    /** The drop as a library: an asset's id is its path, and its export the file, read in place. */
    private class DroppedSource : DeviceChangeSource {
        var files: Map<String, DroppedItem> = emptyMap()

        override suspend fun changes(checkpoint: Map<String, String>, albumIds: Set<String>, wantCurrentIds: Boolean) =
            DeviceChanges(emptyList(), emptyList(), checkpoint, null)

        override suspend fun export(assetId: String, mediaType: BackupMediaType): ExportedAsset {
            val item = files[assetId] ?: throw AssetPermanentlyUnavailableException("not in this drop")
            return ExportedAsset(
                listOf(ExportedPart(ExportedPartRole.Primary, item.file.path, item.media.contentType, isTemporary = false)),
                item.file.name,
                facts = LibraryFacts(folder = item.file.folder),
            )
        }

        override suspend fun albums(): List<DeviceAlbum> = emptyList()
    }

    private companion object {
        const val TAG = "PhotoDrops"
        const val DEDUPE_BATCH = 20
    }
}

internal data class DroppedMedia(val type: BackupMediaType, val contentType: String)

/**
 * A photo by its bytes, a video by its bytes or else its name (a Matroska or WebM has no `ftyp`); null for anything
 * else. An image only its name calls one isn't taken: the builder couldn't read it to make its thumbnails.
 */
internal suspend fun mediaOf(file: DroppedFile, fileOps: FileOperationsProvider): DroppedMedia? {
    val image = contentTypeOfFile(file.path, fileOps)
    if (image.startsWith("image/")) return DroppedMedia(BackupMediaType.Image, image)
    val video = videoContentTypeOfFile(file.path, fileOps).takeUnless(::isUntyped)
        ?: detectContentTypeFromExtensionOrHint(file.name).takeIf { it.startsWith("video/") }
        ?: return null
    return DroppedMedia(BackupMediaType.Video, video)
}
