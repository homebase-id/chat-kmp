package id.homebase.photobase.gallery

import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.DescriptorContent
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.media.MediaLocation
import id.homebase.photobase.backup.PhotoContent
import id.homebase.photobase.parseRecord
import id.homebase.core.photobase.PhotobaseProtocol
import kotlin.uuid.Uuid

data class PhotoGalleryItem(
    val fileId: Uuid,
    val driveId: Uuid,
    val capturedAtMs: Long,
    val keyHeader: KeyHeader,
    val payload: PayloadDescriptor,
    /** An untouched original video's copy to play (UPLOADS.md section 3.6). */
    val playableCopy: PayloadDescriptor? = null,
    /** A Live or motion photo's clip to play (UPLOADS.md section 3.7). */
    val motion: PayloadDescriptor? = null,
    /** Its local tags: the favourites' and its albums'. */
    val tags: Set<Uuid> = emptySet(),
    /** Its header content, a [PhotoContent]: read only when asked for, see [photoContent]. */
    val content: String? = null,
    /** When it reached the drive, and when its record last changed there; 0 when unknown. */
    val backedUpAtMs: Long = 0,
    val changedAtMs: Long = 0,
    /** What all its payloads and their thumbnails take on the drive. */
    val storedBytes: Long? = null,
    val archival: ArchivalStatus = ArchivalStatus.None,
    /** What its comments and reactions point at. */
    val uniqueId: Uuid? = null,
    val globalTransitId: Uuid? = null,
) {
    val favorite: Boolean get() = PhotobaseProtocol.FavoriteTag in tags

    val shelf: PhotoShelf? get() = PhotoShelf.of(archival)

    val band: PhotoBand? get() = PhotoBand.of(archival)

    val archived: Boolean get() = shelf == PhotoShelf.Archive

    /** False for a photo its shelf's gallery leaves out: one in a phone folder, or a copy from an app, on the timeline. */
    val shownOnShelf: Boolean get() = shelf?.shown?.contains(archival) == true

    /** Where it was taken, from its header; parsed each call, so read it once. */
    fun photoContent(): PhotoContent? = parseRecord<PhotoContent>(content, "photo $fileId")

    fun location(): MediaLocation? = photoContent()?.location

    /** What the gallery shows and plays. */
    val shown: PayloadDescriptor get() = playableCopy ?: payload

    /** A video's length: from [shown], as an untouched original isn't probed and its copy is. */
    val videoLengthMs: Long? get() = (shown.descriptorInfo() as? DescriptorContent.VideoFile)?.durationMs
}

fun interface PhotoGallerySource {
    /** The photos of days [fromDay] to [toDay] by day, newest first within each; a day with none is left out. Parses, so not on Main. */
    suspend fun photosOnDays(fromDay: Int, toDay: Int): Map<Int, List<PhotoGalleryItem>>
}

internal fun HomebaseFile.toGalleryItem(): PhotoGalleryItem? {
    val appData = fileMetadata.appData
    if (appData.fileType != PhotobaseProtocol.PhotoFileType) return null
    // A video's playlist is a payload of its own, and not one to show.
    val payloads = fileMetadata.payloads.orEmpty()
    val payload = payloads.firstOrNull { !it.isInternalDescriptor() && it.key != PhotobaseProtocol.LivePhotoVideoPayloadKey } ?: return null
    val live = payloads.firstOrNull { it.key == PhotobaseProtocol.LivePhotoVideoPayloadKey }
    return PhotoGalleryItem(
        fileId = fileId,
        driveId = driveId,
        capturedAtMs = appData.userDate ?: fileMetadata.created.milliseconds,
        keyHeader = keyHeader,
        payload = payload,
        playableCopy = payload.takeIf { it.isVideo() }?.playableCopyIn(payloads),
        motion = live?.playableIn(payloads),
        tags = localTags().toSet(),
        content = appData.content,
        backedUpAtMs = fileMetadata.created.milliseconds,
        changedAtMs = fileMetadata.updated.milliseconds,
        storedBytes = payloads.sumOf { it.storedBytes() }.takeIf { it > 0 },
        archival = appData.archivalStatus ?: ArchivalStatus.None,
        uniqueId = appData.uniqueId,
        globalTransitId = fileMetadata.globalTransitId,
        // Parsed here, off Main, so a tile reading its video's length doesn't decode the copy's descriptor as it composes.
    ).also { it.videoLengthMs }
}

private fun PayloadDescriptor.storedBytes(): Long = (bytesWritten ?: 0) + thumbnails.orEmpty().sumOf { it.bytesWritten ?: 0 }
