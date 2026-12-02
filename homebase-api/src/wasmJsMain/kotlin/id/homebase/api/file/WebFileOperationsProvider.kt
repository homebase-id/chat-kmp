package id.homebase.api.file

import id.homebase.api.util.isBlobUrl
import id.homebase.api.util.jsUint8ArrayToByteArray
import kotlin.js.Promise
import kotlinx.coroutines.await

/**
 * Web file operations, backed by the in-memory wasm [systemFileSystem] (an okio `FakeFileSystem`).
 * Everything lives in RAM and is cleared on page refresh — adequate for the transient temp files
 * the upload/share pipeline produces; durable browser storage (IndexedDB / OPFS) is out of scope
 * for the first-pass wasm support.
 *
 * All behavior is the shared [OkioFileOperationsProvider]; this just binds it to the web filesystem
 * and cache dir. The logic is unit-tested generically in `OkioFileOperationsProviderTest` against a
 * `FakeFileSystem` (the same FS type [systemFileSystem] is on web).
 */
class WebFileOperationsProvider : OkioFileOperationsProvider(systemFileSystem, "/tmp/homebase", downloadLimitBytes = WEB_DOWNLOAD_LIMIT_BYTES) {
    // A picked file stays a blob: URL in JS; Blob.slice reads only the bytes asked for, so a moov is read without the video.
    override suspend fun openRanges(path: String): FileRanges =
        if (path.isBlobUrl()) BlobRanges(fetchBlob(path).await()) else super.openRanges(path)
}

private class BlobRanges(private val blob: JsAny) : FileRanges {
    override suspend fun read(offset: Long, length: Int): ByteArray =
        jsUint8ArrayToByteArray(blobSlice(blob, offset.toDouble(), (offset + length).toDouble()).await())

    override suspend fun size(): Long = blobSize(blob).toLong()
}

private fun fetchBlob(url: String): Promise<JsAny> = js("fetch(url).then(function (r) { return r.blob(); })")

private fun blobSlice(blob: JsAny, start: Double, end: Double): Promise<JsAny> =
    js("blob.slice(start, end).arrayBuffer().then(function (b) { return new Uint8Array(b); })")

private fun blobSize(blob: JsAny): Double = js("blob.size")
