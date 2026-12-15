package id.homebase.api.video

import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.client.drives.files.ThumbnailFile
import id.homebase.api.client.drives.upload.EmbeddedThumb
import kotlin.uuid.Uuid

data class VideoProcessResult(
    val payloads: List<PayloadFile>,
    val thumbnails: List<ThumbnailFile>,
    val videoMetadata: VideoMetadata,
    /** The source's hash, when its payload asked for one ([PayloadFile.sourceHashWhenResolved]) and it could be read. */
    val sourceHash: Uuid? = null,
)