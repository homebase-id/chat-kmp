package id.homebase.photobase.backup

import co.touchlab.kermit.Logger
import id.homebase.api.client.FailureKind
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.upload.UpdateFileByFileIdRequest
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.media.MediaLocation
import id.homebase.api.media.MediaMetadataReader
import id.homebase.api.sync.database.SelectLocationsWithheld
import id.homebase.photobase.info.contentFields
import id.homebase.photobase.info.headerUpdate
import id.homebase.photobase.retryingConflicts
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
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
    private val sync: () -> Unit,
    /** Null when the file has no metadata; throws when it can't be read. */
    private val content: suspend (path: String, mediaType: BackupMediaType) -> PhotoContent? = MediaMetadataReader(fileOps).let { reader ->
        { path, mediaType ->
            // Android's EXIF read takes a file it can't open for one with no metadata; this throws instead.
            fileOps.readFileHeaderBytes(path, maxBytes = 1)
            if (mediaType == BackupMediaType.Video) {
                reader.videoOrThrow(path)?.let { PhotoContent.of(it, LibraryFacts()) }
            } else {
                reader.imageOrThrow(path)?.let { PhotoContent.of(it, LibraryFacts()) }
            }
        }
    },
) {
    private enum class Outcome { Written, Settled, Later, Waiting }

    /** With [limitedAccess] a photo outside the selection looks gone, so it waits. */
    suspend fun repair(limitedAccess: Boolean) {
        ledger.settleLocationsWithheld(MAX_TRIES, limitedAccess)
        var written = 0
        try {
            for (marked in ledger.locationsWithheld(MAX_READS)) {
                val outcome = try {
                    repair(marked, limitedAccess)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(tag = TAG, throwable = e) { "couldn't give ${marked.uniqueId} its location" }
                    // Can't tell this photo's fault from the phone's or server's: no try is charged, and it goes last so
                    // it can't hold up the rest.
                    if (e is UnreadablePhoto || FailureKind.of(e) != FailureKind.Other) {
                        ledger.requeueLocationWithheld(marked.uniqueId)
                        return
                    }
                    Outcome.Later
                }
                when (outcome) {
                    Outcome.Later -> ledger.deferLocationWithheld(marked.uniqueId)
                    Outcome.Written -> written++
                    Outcome.Settled, Outcome.Waiting -> {}
                }
                if (outcome == Outcome.Written || outcome == Outcome.Settled) ledger.clearLocationWithheld(marked.uniqueId)
            }
        } finally {
            if (written > 0) {
                Logger.i(tag = TAG) { "gave $written photos the location withheld when they were sent" }
                sync()
            }
        }
    }

    private suspend fun repair(marked: SelectLocationsWithheld, limitedAccess: Boolean): Outcome {
        val mediaType = BackupMediaType.ofCode(marked.mediaType)
        val exported = try {
            source.export(marked.deviceAssetId, mediaType)
        } catch (_: AssetPermanentlyUnavailableException) {
            return if (limitedAccess) Outcome.Waiting else Outcome.Settled
        } catch (_: AssetNotOnDeviceException) {
            return Outcome.Later
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw UnreadablePhoto(e)
        }
        val onPhone = try {
            content(exported.parts.first { it.role == ExportedPartRole.Primary }.path, mediaType)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw UnreadablePhoto(e)
        } finally {
            exported.deleteTemporaryParts(fileOps)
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

    private class UnreadablePhoto(cause: Exception) : Exception(cause)

    private companion object {
        const val TAG = "LocationRepair"
        const val MAX_READS = 100
        const val MAX_TRIES = 5
    }
}

/** [stored] PhotoContent with [at] put in; null when it has a location already, a place set by hand, or can't be read. */
internal fun withRestoredLocation(stored: String?, at: MediaLocation): String? {
    val fields = if (stored == null) emptyMap() else runCatching { Json.parseToJsonElement(stored).jsonObject }.getOrNull() ?: return null
    if (fields["latitude"].let { it != null && it !is JsonNull } || (fields["placeByHand"] as? JsonPrimitive)?.booleanOrNull == true) return null
    // Unversioned content gets 1, as an edit does: this writes only the location, not 2's every field.
    val version = if ("v" in fields) emptyMap() else mapOf("v" to JsonPrimitive(1))
    return JsonObject(fields + version + at.contentFields()).toString()
}
