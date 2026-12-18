package id.homebase.photobase.backup

import id.homebase.api.image.ImageMetadata
import id.homebase.api.media.MediaLocation
import id.homebase.api.media.VideoCaptureMetadata
import id.homebase.api.util.truncateToCodePoints
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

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
    /** When userDate was set by hand, which then wins over the original's EXIF time; [utcOffsetSeconds] is then its zone. */
    val timeSetAtMs: Long? = null,
    /** The place was set by hand: the original's GPS details no longer describe it. */
    val placeByHand: Boolean? = null,
    /** For a copy from an app, the id the sender gave the picture (UPLOADS.md section 3.8); never its uniqueId. */
    val sourceHash: Uuid? = null,
) {
    val location: MediaLocation?
        get() = if (latitude != null && longitude != null) MediaLocation(latitude, longitude, altitude) else null

    companion object {
        // 2: written with every field above, so one that is absent wasn't in the file or the library.
        const val CURRENT_VERSION = 2

        // Any of them can be junk of any length, and the header's 7 KB must still hold.
        private const val MAX_TEXT = 100

        fun of(photo: ImageMetadata?, facts: LibraryFacts) = of(
            photo?.latitude, photo?.longitude, photo?.altitudeMeters, photo?.captureUtcOffset?.totalSeconds,
            photo?.cameraMake, photo?.cameraModel, photo?.lensModel, facts,
        )

        fun of(video: VideoCaptureMetadata?, facts: LibraryFacts) = of(
            video?.location?.latitude, video?.location?.longitude, video?.location?.altitude, video?.captureUtcOffset?.totalSeconds,
            video?.cameraMake, video?.cameraModel, video?.lensModel, facts,
        )

        /** A server copy's, from what its source's header says (UPLOADS.md section 3.9). */
        fun copied(latitude: Double?, longitude: Double?, altitude: Double?, utcOffsetSeconds: Int?, make: String?, model: String?) =
            of(latitude, longitude, altitude, utcOffsetSeconds, make, model, null, LibraryFacts(fromApp = true))

        private fun of(
            latitude: Double?, longitude: Double?, altitude: Double?, utcOffsetSeconds: Int?,
            make: String?, model: String?, lens: String?, facts: LibraryFacts,
        ) = PhotoContent(
            latitude = latitude,
            longitude = longitude,
            altitude = altitude,
            utcOffsetSeconds = utcOffsetSeconds,
            cameraMake = make?.truncateToCodePoints(MAX_TEXT),
            cameraModel = model?.truncateToCodePoints(MAX_TEXT),
            lensModel = lens?.truncateToCodePoints(MAX_TEXT),
            folder = facts.folder?.truncateToCodePoints(MAX_TEXT),
            kinds = facts.kinds.sorted().ifEmpty { null },
            favorite = facts.favorite,
            sourceHash = facts.sourceHash,
        )
    }
}

/** The library's own kinds of photo and video, named the same on every platform. */
object PhotoKinds {
    const val SCREENSHOT = "screenshot"
    const val PANORAMA = "panorama"
    /** iOS's depth effect. */
    const val PORTRAIT = "portrait"
    const val BURST = "burst"
    /** iOS's high frame rate. */
    const val SLOW_MOTION = "slowMotion"
    const val TIMELAPSE = "timelapse"
    const val CINEMATIC = "cinematic"
}

/** EXIF wall-clock without an offset is read in the phone's zone, the same guess the camera made. */
fun captureTimeMs(metadata: ImageMetadata?, fallbackMs: Long, zone: TimeZone = TimeZone.currentSystemDefault()): Long {
    val capturedAt = metadata?.capturedAt ?: return fallbackMs
    val offset = metadata.captureUtcOffset
    val instant = if (offset != null) capturedAt.toInstant(offset) else capturedAt.toInstant(zone)
    return instant.toEpochMilliseconds()
}
