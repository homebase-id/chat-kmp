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
import id.homebase.photobase.info.headerUpdate
import id.homebase.photobase.mergedContent
import id.homebase.photobase.retryingConflicts
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
    private val location: suspend (path: String, mediaType: BackupMediaType) -> MediaLocation? = MediaMetadataReader(fileOps).let { reader ->
        { path, mediaType ->
            if (mediaType == BackupMediaType.Video) {
                PhotoContent.of(reader.video(path), LibraryFacts()).location
            } else {
                PhotoContent.of(reader.image(path), LibraryFacts()).location
            }
        }
    },
) {
    private enum class Outcome { Written, Settled, Later }

    /** Stops when [isExpired] or the server can't be reached; what's left waits for a later run. */
    suspend fun repair(isExpired: () -> Boolean) {
        val later = mutableSetOf<String>()
        var written = 0
        try {
            while (!isExpired()) {
                val batch = ledger.locationsWithheld(BATCH + later.size).filter { it.uniqueId !in later }
                if (batch.isEmpty()) return
                for (marked in batch) {
                    if (isExpired()) return
                    val outcome = try {
                        repair(marked)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.w(tag = TAG, throwable = e) { "couldn't give ${marked.uniqueId} its location" }
                        if (FailureKind.of(e).clearsUpByItself) return
                        Outcome.Later
                    }
                    when (outcome) {
                        Outcome.Later -> later += marked.uniqueId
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

    private suspend fun repair(marked: DeviceBackupLocationWithheld): Outcome {
        val row = ledger.row(marked.deviceAssetId)
        if (row == null || row.state in GONE_OR_SKIPPED) return Outcome.Settled
        // Until the send is confirmed there's no header to write to.
        if (row.state != BackupState.Done.code) return Outcome.Later
        val found = try {
            readLocation(row.deviceAssetId, BackupMediaType.ofCode(row.mediaType))
        } catch (_: AssetPermanentlyUnavailableException) {
            return Outcome.Settled
        } catch (_: AssetNotOnDeviceException) {
            return Outcome.Later
        } ?: return Outcome.Settled
        val uniqueId = Uuid.parse(marked.uniqueId)
        return retryingConflicts("location of $uniqueId", TAG) {
            val existing = header(uniqueId)?.takeIf { it.fileState != FileState.Deleted } ?: return@retryingConflicts Outcome.Settled
            val content = withRestoredLocation(existing.fileMetadata.appData.content, found) ?: return@retryingConflicts Outcome.Settled
            update(headerUpdate(existing, content))
            Outcome.Written
        }
    }

    private suspend fun readLocation(assetId: String, mediaType: BackupMediaType): MediaLocation? {
        val exported = source.export(assetId, mediaType)
        try {
            val primary = exported.parts.first { it.role == ExportedPartRole.Primary }
            return location(primary.path, mediaType)
        } finally {
            exported.deleteTemporaryParts(fileOps)
        }
    }

    private companion object {
        const val TAG = "LocationRepair"
        const val BATCH = 50
        val GONE_OR_SKIPPED = listOf(BackupState.DeletedOnDevice.code, BackupState.Skipped.code)
    }
}

/** [stored] PhotoContent with [at] put in; null when it has a location already, or a place set by hand. */
internal fun withRestoredLocation(stored: String?, at: MediaLocation): String? {
    val fields = stored?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }.orEmpty()
    if ("latitude" in fields || fields["placeByHand"]?.jsonPrimitive?.booleanOrNull == true) return null
    val set = buildMap {
        put("latitude", JsonPrimitive(at.latitude))
        put("longitude", JsonPrimitive(at.longitude))
        at.altitude?.let { put("altitude", JsonPrimitive(it)) }
    }
    return mergedContent(stored, JsonObject(set))
}
