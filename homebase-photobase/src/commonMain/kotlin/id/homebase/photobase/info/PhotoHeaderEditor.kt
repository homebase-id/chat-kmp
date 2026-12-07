package id.homebase.photobase.info

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.upload.UpdateFileByFileIdRequest
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.media.MediaLocation
import id.homebase.photobase.backup.PhotoContent
import id.homebase.photobase.headerOnlyUpdate
import id.homebase.photobase.mergedContent
import id.homebase.photobase.retryingConflicts
import kotlinx.datetime.UtcOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** A change to a photo's header: the original file and its EXIF stay as the camera wrote them. */
sealed interface PhotoEdit {
    /** [offset] null: the photo had no zone, and still hasn't. */
    data class Time(val at: Instant, val offset: UtcOffset?) : PhotoEdit

    /** Null removes it. */
    data class Place(val at: MediaLocation?) : PhotoEdit
}

/** Writes a [PhotoEdit] to the photo's header on the drive, keeping the rest of the header as it is. */
class PhotoHeaderEditor(
    private val header: suspend (driveId: Uuid, fileId: Uuid) -> HomebaseFile?,
    private val update: suspend (UpdateFileByFileIdRequest) -> Unit,
    /** Brings the change back into the local index, so the gallery moves the photo to its new day. */
    private val sync: () -> Unit,
) {
    suspend fun save(driveId: Uuid, fileId: Uuid, edit: PhotoEdit) {
        retryingConflicts("photo $fileId", "PhotoHeaderEditor") {
            val existing = header(driveId, fileId) ?: throw IllegalStateException("photo $fileId is gone")
            update(request(existing, edit))
        }
        sync()
    }

    private suspend fun request(existing: HomebaseFile, edit: PhotoEdit) = headerUpdate(
        existing,
        content = editedContent(existing.fileMetadata.appData.content, edit),
        userDate = if (edit is PhotoEdit.Time) edit.at.toEpochMilliseconds() else existing.fileMetadata.appData.userDate,
    )
}

/** [existing]'s header with [content] and [userDate]: its payloads, thumbnails and the rest of its header stay as they are. */
internal suspend fun headerUpdate(existing: HomebaseFile, content: String, userDate: Long? = existing.fileMetadata.appData.userDate): UpdateFileByFileIdRequest {
    val appData = existing.fileMetadata.appData
    val keyHeader = existing.keyHeader.withNewIv()
    val metadata = UploadFileMetadata(
        allowDistribution = false,
        isEncrypted = existing.serverFileIsEncrypted,
        accessControlList = existing.serverMetadata.accessControlList,
        versionTag = existing.fileMetadata.versionTag,
        appData = UploadAppFileMetaData(
            uniqueId = appData.uniqueId,
            tags = appData.tags,
            fileType = appData.fileType,
            dataType = appData.dataType,
            userDate = userDate,
            groupId = appData.groupId,
            archivalStatus = appData.archivalStatus,
            content = content,
            previewThumbnail = appData.previewThumbnail,
        ),
    )
    return UpdateFileByFileIdRequest(
        driveId = existing.driveId,
        fileId = existing.fileId,
        keyHeader = keyHeader,
        instructions = headerOnlyUpdate(),
        metadata = metadata.encryptContent(keyHeader),
    )
}

/** [stored] PhotoContent with [edit] applied. A moved place drops the old altitude, which was the old place's. */
internal fun editedContent(stored: String?, edit: PhotoEdit): String {
    // A stored version stays. An unversioned header gets 1: an edit reads nothing from the file, so it can't claim 2's every-field-written.
    val versioned = stored?.let { runCatching { Json.parseToJsonElement(it).jsonObject.containsKey("v") }.getOrNull() } == true
    val version = if (versioned) emptyMap() else mapOf("v" to JsonPrimitive(1))
    return when (edit) {
        is PhotoEdit.Time -> {
            val set = version + ("timeSetAtMs" to JsonPrimitive(Clock.System.now().toEpochMilliseconds())) +
                listOfNotNull(edit.offset?.let { "utcOffsetSeconds" to JsonPrimitive(it.totalSeconds) })
            mergedContent(stored, JsonObject(set), remove = setOf("utcOffsetSeconds"))
        }
        is PhotoEdit.Place -> {
            val at = edit.at
            val set = buildMap {
                putAll(version)
                put("placeByHand", JsonPrimitive(true))
                if (at != null) {
                    putAll(at.contentFields())
                }
            }
            mergedContent(stored, JsonObject(set), remove = setOf("latitude", "longitude", "altitude"))
        }
    }
}

/** [MediaLocation] as PhotoContent's fields. */
internal fun MediaLocation.contentFields(): Map<String, JsonPrimitive> = buildMap {
    put("latitude", JsonPrimitive(latitude))
    put("longitude", JsonPrimitive(longitude))
    altitude?.let { put("altitude", JsonPrimitive(it)) }
}
