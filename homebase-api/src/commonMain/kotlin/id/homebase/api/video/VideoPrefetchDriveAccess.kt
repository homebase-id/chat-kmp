package id.homebase.api.video

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.BytesResponse
import kotlin.uuid.Uuid

/** One video's payload reads, from [id.homebase.api.client.payload.PayloadReader.videoAccess]; a fake stands in for it in tests. */
interface VideoPrefetchDriveAccess {
    suspend fun prefetchPayload(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        onDownloadProgress: ((Float) -> Unit)? = null,
    )

    suspend fun prefetchPayloadChunk(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        chunkStart: Long,
        chunkLength: Long,
        onDownloadProgress: ((Float) -> Unit)? = null,
    )

    suspend fun getPayloadBytesDecrypted(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        keyHeader: KeyHeader,
        onDownloadProgress: ((Float) -> Unit)? = null,
    ): BytesResponse?

    /**
     * One HLS segment by its playlist byte range, decrypted on its own as it was encrypted: under [keyHeader]'s key and
     * IV, which [id.homebase.api.video.hls.readHls] sets to the IV the playlist names, as AVPlayer reads it on iOS; its
     * own padding is checked. A response not marked `payloadencrypted` is a segment stored in the clear. Null on 404.
     */
    suspend fun getSegmentDecrypted(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        keyHeader: KeyHeader,
        chunkStart: Long,
        chunkLength: Long,
    ): ByteArray?

    /**
     * The whole payload streamed to [outputPath], never held in memory, for [resolveVideoContent]'s non-segmented
     * MP4s; false on 404.
     */
    suspend fun streamPayloadDecryptedToPath(
        driveId: Uuid,
        fileId: Uuid,
        key: String,
        keyHeader: KeyHeader,
        outputPath: String,
        onProgress: ((Float) -> Unit)? = null,
    ): Boolean
}
