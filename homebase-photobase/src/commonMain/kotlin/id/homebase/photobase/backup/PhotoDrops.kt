package id.homebase.photobase.backup

import co.touchlab.kermit.Logger
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.contentTypeFromBytes
import id.homebase.api.file.detectContentTypeFromExtensionOrHint
import id.homebase.api.file.isUntyped
import id.homebase.api.file.videoContentTypeFromBytes
import id.homebase.api.sync.database.DeviceBackupAsset
import id.homebase.api.sync.database.OutboxSync
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.upload.UploadService
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid

/** A file dropped onto the gallery, or found in a dropped folder. [folder] is its directory's own name, as Android's library names one. */
data class DroppedFile(val path: String, val name: String, val folder: String?, val modifiedAtMs: Long, val sizeBytes: Long)

/** What a drop held, its folders walked; [unreadable] entries couldn't be listed or read. */
data class DroppedFiles(val files: List<DroppedFile>, val unreadable: Int = 0)

/**
 * Lists what was dropped: a dropped file as it is, a dropped folder's files at any depth. A dropped link is followed;
 * links inside a folder aren't, so none can loop. Files and folders named with a leading dot, or hidden by the system,
 * are left out inside a folder. App packages such as a Photos library are left out, dropped or inside a folder: their
 * files are the app's own copies, not the user's photos.
 * An entry that can't be listed counts in [DroppedFiles.unreadable] and the rest of the drop goes on.
 */
fun interface DroppedFileReader {
    suspend fun read(dropped: List<PlatformFile>): DroppedFiles
}

/** Null where nothing with a path on disk can be dropped onto the gallery: Android and iOS have no drag source, and a browser gives no path. */
expect fun droppedFileReader(): DroppedFileReader?

/** [total] is null while the drop is still being read and checked against the drive. */
data class PhotoDropProgress(val done: Int = 0, val total: Int? = null)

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
        /** The first failure, for the user to act on; null when all that failed couldn't be read. */
        val failure: PhotoDropFailure?,
        /** With the Outbox, which keeps retrying them: the drive was full or out of reach when it tried. */
        val retrying: Int = 0,
    ) : PhotoDropOutcome
}

sealed interface PhotoDropFailure {
    data class ChangedWhileAdding(val name: String) : PhotoDropFailure

    /** In Photos, but couldn't be moved out of an imported folder: a file of that name is already where it goes. */
    data class NotMoved(val name: String) : PhotoDropFailure

    /** In the words of the step that failed, the server's included; null when it gave none. */
    data class Said(val reason: String?) : PhotoDropFailure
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
) {
    val isSupported: Boolean get() = reader != null

    private val _progress = MutableStateFlow<PhotoDropProgress?>(null)
    val progress: StateFlow<PhotoDropProgress?> = _progress.asStateFlow()

    // Kept until the gallery has shown it: a drop that ends while the screen is away is told when it's back.
    private val _outcome = MutableStateFlow<PhotoDropOutcome?>(null)
    val outcome: StateFlow<PhotoDropOutcome?> = _outcome.asStateFlow()

    fun outcomeShown(shown: PhotoDropOutcome) {
        _outcome.compareAndSet(shown, null)
    }

    /** Does nothing while another drop is going. */
    fun drop(dropped: List<PlatformFile>) {
        val reader = reader ?: return
        if (!_progress.compareAndSet(null, PhotoDropProgress())) return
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
            _outcome.value = outcome
        }
    }

    internal suspend fun add(dropped: DroppedFiles): PhotoDropOutcome {
        drive.notReadyNow()?.let { return PhotoDropOutcome.Blocked(it) }
        if (isStorageFull()) return PhotoDropOutcome.Blocked(BackupPauseReason.StorageFull)
        if (!outboxSync.isCurrentlyOnline()) return PhotoDropOutcome.Blocked(BackupPauseReason.NoNetwork)

        val failures = mutableListOf<PhotoDropFailure>()
        var notMedia = 0
        val items = mutableListOf<DroppedItem>()
        val exports = DroppedSource()
        val hasher = AssetHasher(HashedExports(exports, fileOps), fileOps)
        for (file in dropped.files) {
            try {
                val media = mediaOf(file, fileOps)
                if (media == null) notMedia++ else items += DroppedItem(file, media, HashedAsset(listOf(hasher.digest(file.path))))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "couldn't read ${file.path}" }
                failures += PhotoDropFailure.Said(e.message)
            }
        }

        val unique = items.distinctBy { it.hashed.uniqueId }
        val onServer = unique.chunked(DEDUPE_BATCH).fold(OnServer(emptySet())) { found, batch ->
            found + dedupe.existing(batch.map { it.hashed.uniqueId })
        }
        val toSend = unique.filter { it.hashed.uniqueId !in onServer.has && it.hashed.uniqueId !in onServer.deletedForGood }
        exports.files = toSend.associateBy { it.file.path }
        val requests = BackupRequestBuilder(fileOps, hasher, settings)
        val uploader = OutboxBackupUploader(fileOps, exports, hasher, requests, outboxSync, uploadService, scope)
        val (sent, retrying) = send(toSend, uploader, failures)
        return PhotoDropOutcome.Done(
            added = sent,
            alreadyThere = items.size - unique.size + unique.count { it.hashed.uniqueId in onServer.has },
            deletedBefore = unique.count { it.hashed.uniqueId in onServer.deletedForGood },
            notMedia = notMedia,
            failed = failures.size + dropped.unreadable,
            failure = failures.firstOrNull(),
            retrying = retrying,
        )
    }

    /**
     * Hands [items] off a few at a time, as each would sit on disk encrypted, and waits for each one's first verdict:
     * sent, dropped, or failed and left to the Outbox's retries. Returns how many were sent and how many are retrying.
     */
    private suspend fun send(items: List<DroppedItem>, uploader: OutboxBackupUploader, failures: MutableList<PhotoDropFailure>): Pair<Int, Int> {
        if (items.isEmpty()) return 0 to 0
        return coroutineScope { sendAll(items, uploader, failures) }
    }

    private suspend fun CoroutineScope.sendAll(items: List<DroppedItem>, uploader: OutboxBackupUploader, failures: MutableList<PhotoDropFailure>): Pair<Int, Int> {
        _progress.value = PhotoDropProgress(0, items.size)
        val waiting = MutableStateFlow<Set<Uuid>>(emptySet())
        val dropped = MutableStateFlow<List<PhotoDropFailure>>(emptyList())
        val sent = MutableStateFlow(0)
        val retrying = MutableStateFlow(0)
        val done = MutableStateFlow(0)

        fun settled() {
            _progress.value = PhotoDropProgress(done.updateAndGet { it + 1 }, items.size)
        }
        // Listening before the first hand-off: a small photo's verdict can beat its hand-off's return.
        val verdicts = launch(start = CoroutineStart.UNDISPATCHED) {
            eventBus.events.collect { event ->
                val (driveId, id) = when (event) {
                    is BackendEvent.OutboxEvent.ItemCompleted -> event.driveId to event.uniqueId
                    is BackendEvent.OutboxEvent.OutboxItemDropped -> event.driveId to event.uniqueId
                    is BackendEvent.OutboxEvent.ItemFailed -> event.driveId to event.uniqueId
                    else -> return@collect
                }
                if (driveId != PhotobaseProtocol.DriveAlias || id !in waiting.value) return@collect
                when (event) {
                    is BackendEvent.OutboxEvent.OutboxItemDropped -> {
                        Logger.w(tag = TAG) { "Outbox dropped $id: ${event.reason}" }
                        dropped.update { it + PhotoDropFailure.Said(event.reason) }
                    }
                    is BackendEvent.OutboxEvent.ItemFailed -> retrying.update { it + 1 }
                    else -> sent.update { it + 1 }
                }
                waiting.update { it - id }
                settled()
            }
        }
        for (item in items) {
            waiting.first { it.size < MAX_OUTBOX_HANDED_OFF }
            val id = item.hashed.uniqueId
            // Already queued by an earlier drop, it has no verdict coming until its next retry.
            if (outboxSync.pendingUploadType(PhotobaseProtocol.DriveAlias, id) != null) {
                retrying.update { it + 1 }
                settled()
                continue
            }
            waiting.update { it + id }
            val handedOff = try {
                uploader.handOff(item.row(), id, Unguarded)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "couldn't hand off ${item.file.path}" }
                failures += PhotoDropFailure.Said(e.message)
                null
            }
            if (handedOff != HandOffResult.Queued) {
                if (handedOff == HandOffResult.ChangedUnderUs) failures += PhotoDropFailure.ChangedWhileAdding(item.file.name)
                waiting.update { it - id }
                settled()
            }
            outboxSync.send()
        }
        waiting.first { it.isEmpty() }
        verdicts.cancel()
        failures += dropped.value
        return sent.value to retrying.value
    }

    private companion object {
        const val TAG = "PhotoDrops"
    }
}

internal sealed interface OneDrop {
    data object NotMedia : OneDrop

    data object DeletedForGood : OneDrop

    data class AlreadyThere(val uniqueId: Uuid) : OneDrop

    data class Queued(val uniqueId: Uuid) : OneDrop

    data object ChangedWhileAdding : OneDrop
}

/**
 * One file sent as a drop sends each, with [facts] for its upload, and handed to the Outbox without waiting on it.
 * [uniqueIdOf] picks its `uniqueId`, by default its bytes'; either one already on the drive is the file there.
 */
internal suspend fun dropOne(
    file: DroppedFile,
    facts: LibraryFacts,
    uniqueIdOf: (DroppedMedia, HashedAsset) -> Uuid = { _, hashed -> hashed.uniqueId },
    settings: () -> BackupSettings,
    fileOps: FileOperationsProvider,
    dedupe: BackupDedupe,
    outboxSync: OutboxSync,
    uploadService: UploadService,
    scope: CoroutineScope,
): OneDrop {
    val media = mediaOf(file, fileOps) ?: return OneDrop.NotMedia
    val exports = DroppedSource { facts }
    val hasher = AssetHasher(HashedExports(exports, fileOps), fileOps)
    val hashed = HashedAsset(listOf(hasher.digest(file.path)))
    val id = uniqueIdOf(media, hashed)
    val item = DroppedItem(file, media, hashed, id)
    val ids = listOf(id, hashed.uniqueId).distinct()
    val onServer = dedupe.existing(ids)
    if (ids.any { it in onServer.deletedForGood }) return OneDrop.DeletedForGood
    ids.firstOrNull { it in onServer.has }?.let { return OneDrop.AlreadyThere(it) }
    exports.files = mapOf(file.path to item)
    val uploader = OutboxBackupUploader(fileOps, exports, hasher, BackupRequestBuilder(fileOps, hasher, settings), outboxSync, uploadService, scope)
    return if (uploader.handOff(item.row(), id, Unguarded) == HandOffResult.Queued) OneDrop.Queued(id) else OneDrop.ChangedWhileAdding
}

internal class DroppedItem(val file: DroppedFile, val media: DroppedMedia, val hashed: HashedAsset, val uniqueId: Uuid = hashed.uniqueId) {
    // A drop is its one attempt: a clip that won't transcode costs the motion now, never the photo.
    fun row() = DeviceBackupAsset(
        deviceAssetId = file.path,
        albumIds = "",
        mediaType = media.type.code,
        createdAt = file.modifiedAtMs,
        modifiedAt = file.modifiedAtMs,
        size = file.sizeBytes,
        contentHash = hashed.contentHash,
        uniqueId = uniqueId.toString(),
        state = BackupState.Hashed.code,
        attempts = (BackupLedger.MAX_ATTEMPTS - 1).toLong(),
        lastError = null,
        nextAttemptAt = 0,
        uploadTaskId = null,
    )
}

/** The drop as a library: an asset's id is its path, and its export the file, read in place. */
internal class DroppedSource(private val facts: (DroppedFile) -> LibraryFacts = { LibraryFacts(folder = it.folder) }) : DeviceChangeSource {
    @Volatile
    var files: Map<String, DroppedItem> = emptyMap()

    override suspend fun changes(checkpoint: Map<String, String>, albumIds: Set<String>, wantListing: Boolean) =
        DeviceChanges(emptyList(), emptyList(), checkpoint, null)

    override suspend fun export(assetId: String, mediaType: BackupMediaType): ExportedAsset {
        val item = files[assetId] ?: throw AssetPermanentlyUnavailableException("not in this drop")
        return ExportedAsset(
            listOf(ExportedPart(ExportedPartRole.Primary, item.file.path, item.media.contentType, isTemporary = false)),
            item.file.name,
            facts = facts(item.file),
        )
    }

    override suspend fun albums(): List<DeviceAlbum> = emptyList()
}

internal data class DroppedMedia(val type: BackupMediaType, val contentType: String)

/**
 * A photo by its bytes; a video by its name, typed by its bytes where they say. Null for anything else. An `ftyp` alone
 * isn't a video (an M4A song, a Canon CR3 raw), and an image only its name calls one couldn't be read for thumbnails.
 */
internal suspend fun mediaOf(file: DroppedFile, fileOps: FileOperationsProvider): DroppedMedia? {
    val header = fileOps.readFileHeaderBytes(file.path)
    val image = contentTypeFromBytes(header)
    if (image.startsWith("image/")) return DroppedMedia(BackupMediaType.Image, image)
    val byName = detectContentTypeFromExtensionOrHint(file.name).takeIf { it.startsWith("video/") } ?: return null
    return DroppedMedia(BackupMediaType.Video, videoContentTypeFromBytes(header).takeUnless(::isUntyped) ?: byName)
}
