package id.homebase.photobase.backup

import co.touchlab.kermit.Logger
import id.homebase.api.client.FailureKind
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.upload.UpdateFileByFileIdRequest
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.media.MediaLocation
import id.homebase.api.media.MediaMetadataReader
import id.homebase.api.sync.database.DeviceBackupLocationWithheld
import id.homebase.photobase.info.contentFields
import id.homebase.photobase.info.headerUpdate
import id.homebase.photobase.mergedContent
import id.homebase.photobase.retryingConflicts
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.uuid.Uuid

/**
 * Gives a photo sent while the OS withheld its location ([BackupLedger.markLocationWithheld]) that location, read from
 * the photo still on the phone. Only the header changes: nothing is uploaded again. Call it only once access is granted.
 */
class LocationRepair(
    private val ledger: BackupLedger,
    private val source: DeviceChangeSource,
    private val fileOps: FileOperationsProvider,
    private val header: suspend (uniqueId: Uuid) -> HomebaseFile?,
    private val update: suspend (UpdateFileByFileIdRequest) -> Unit,
    /** Brings the new headers into the local index. */
    private val sync: () -> Unit,
    /** Null when the file has no metadata or couldn't be read. */
    private val content: suspend (path: String, mediaType: BackupMediaType) -> PhotoContent? = MediaMetadataReader(fileOps).let { reader ->
        { path, mediaType ->
            if (mediaType == BackupMediaType.Video) {
                reader.video(path)?.let { PhotoContent.of(it, LibraryFacts()) }
            } else {
                reader.image(path)?.let { PhotoContent.of(it, LibraryFacts()) }
            }
        }
    },
) {
    private enum class Outcome { Written, Settled, Later }

    private var reads = 0

    /**
     * Stops when [isExpired], after [MAX_READS] photos, or when the server can't be reached; what's left waits for a
     * later run, the photos put off least often first. With [limitedAccess] a photo outside the selection looks gone,
     * so it keeps its mark.
     */
    suspend fun repair(limitedAccess: Boolean, isExpired: () -> Boolean) {
        val later = mutableSetOf<String>()
        var written = 0
        reads = 0
        try {
            while (!isExpired()) {
                val batch = ledger.locationsWithheld(BATCH + later.size).filter { it.uniqueId !in later }
                if (batch.isEmpty()) return
                for (marked in batch) {
                    if (isExpired() || reads >= MAX_READS) return
                    val outcome = try {
                        repair(marked, limitedAccess)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.w(tag = TAG, throwable = e) { "couldn't give ${marked.uniqueId} its location" }
                        if (FailureKind.of(e).clearsUpByItself) return
                        Outcome.Later
                    }
                    when (outcome) {
                        Outcome.Later -> {
                            later += marked.uniqueId
                            ledger.deferLocationWithheld(marked.uniqueId)
                        }
                        Outcome.Written -> written++
                        Outcome.Settled -> {}
                    }
                    if (outcome != Outcome.Later) ledger.clearLocationWithheld(marked.uniqueId)
                }
            }
        } finally {
            if (written > 0) {
                Logger.i(tag = TAG) { "gave $written photos the location withheld when they were sent" }
                sync()
            }
        }
    }

    private suspend fun repair(marked: DeviceBackupLocationWithheld, limitedAccess: Boolean): Outcome {
        val row = ledger.row(marked.deviceAssetId) ?: return Outcome.Settled
        if (row.state == BackupState.Skipped.code) return Outcome.Settled
        // Until the send is confirmed there's no header to write to.
        if (row.state != BackupState.Done.code) return Outcome.Later
        // Changed and sent again as another file: the phone's copy is no longer this one's.
        if (row.uniqueId != marked.uniqueId) return Outcome.Settled
        reads++
        val onPhone = try {
            readContent(row.deviceAssetId, BackupMediaType.ofCode(row.mediaType))
        } catch (_: AssetPermanentlyUnavailableException) {
            // With limited access a photo outside the selection looks gone.
            return if (limitedAccess) Outcome.Later else Outcome.Settled
        } catch (_: AssetNotOnDeviceException) {
            return Outcome.Later
        }
        val found = onPhone?.location ?: return Outcome.Settled
        val uniqueId = Uuid.parse(marked.uniqueId)
        return retryingConflicts("location of $uniqueId", TAG) {
            // Null can be a proxy's 404 as well as a file the identity no longer has.
            val existing = header(uniqueId) ?: return@retryingConflicts Outcome.Later
            if (existing.fileState == FileState.Deleted) return@retryingConflicts Outcome.Settled
            val content = withRestoredLocation(existing.fileMetadata.appData.content, found) ?: return@retryingConflicts Outcome.Settled
            update(headerUpdate(existing, content))
            Outcome.Written
        }
    }

    private suspend fun readContent(assetId: String, mediaType: BackupMediaType): PhotoContent? {
        val exported = source.export(assetId, mediaType)
        try {
            val primary = exported.parts.first { it.role == ExportedPartRole.Primary }
            return content(primary.path, mediaType)
        } finally {
            exported.deleteTemporaryParts(fileOps)
        }
    }

    private companion object {
        const val TAG = "LocationRepair"
        const val BATCH = 50
        const val MAX_READS = 2 * BATCH
    }
}

/** [stored] PhotoContent with [at] put in; null when it has a location already, or a place set by hand. */
internal fun withRestoredLocation(stored: String?, at: MediaLocation): String? {
    val fields = stored?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }.orEmpty()
    if ("latitude" in fields || fields["placeByHand"]?.jsonPrimitive?.booleanOrNull == true) return null
    return mergedContent(stored, JsonObject(at.contentFields()))
}
