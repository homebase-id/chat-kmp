package id.homebase.photobase.backup

import id.homebase.api.image.ImageMetadata
import id.homebase.api.media.VideoMetadata
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.Serializable

/**
 * The header content of a photo file, encrypted with it. The capture date rides in `userDate`, the id in `uniqueId`.
 * Search reads only headers, so whatever it may need from the file or the phone's library goes here; absent is unknown.
 */
@Serializable
data class PhotoContent(
    val v: Int = CURRENT_VERSION,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val altitude: Double? = null,
    /** The camera clock's offset from UTC, for `userDate` in the place's own time. */
    val utcOffsetSeconds: Int? = null,
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val lensModel: String? = null,
    val folder: String? = null,
    /** [PhotoKinds]. */
    val kinds: List<String>? = null,
    /** In the phone's library when it was backed up. */
    val favorite: Boolean? = null,
) {
    companion object {
        // 2: written with every field above, so one that is absent wasn't in the file or the library.
        const val CURRENT_VERSION = 2

        fun of(photo: ImageMetadata?, facts: LibraryFacts) = PhotoContent(
            latitude = photo?.latitude,
            longitude = photo?.longitude,
            altitude = photo?.altitudeMeters,
            utcOffsetSeconds = photo?.captureUtcOffset?.totalSeconds,
            cameraMake = photo?.cameraMake,
            cameraModel = photo?.cameraModel,
            lensModel = photo?.lensModel,
        ).with(facts)

        fun of(video: VideoMetadata?, facts: LibraryFacts) = PhotoContent(
            latitude = video?.location?.latitude,
            longitude = video?.location?.longitude,
            altitude = video?.location?.altitude,
            utcOffsetSeconds = video?.captureUtcOffset?.totalSeconds,
            cameraMake = video?.cameraMake,
            cameraModel = video?.cameraModel,
        ).with(facts)

        private fun PhotoContent.with(facts: LibraryFacts) =
            copy(folder = facts.folder, kinds = facts.kinds.sorted().ifEmpty { null }, favorite = facts.favorite)
    }
}

/** EXIF wall-clock without an offset is read in the phone's zone, the same guess the camera made. */
fun captureTimeMs(metadata: ImageMetadata?, fallbackMs: Long, zone: TimeZone = TimeZone.currentSystemDefault()): Long {
    val capturedAt = metadata?.capturedAt ?: return fallbackMs
    val offset = metadata.captureUtcOffset
    val instant = if (offset != null) capturedAt.toInstant(offset) else capturedAt.toInstant(zone)
    return instant.toEpochMilliseconds()
}
