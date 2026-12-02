package id.homebase.api.file

import id.homebase.api.util.pickedFile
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
    // A picked file stays a File in JS, behind its blob: URL: sized and read a slice at a time (openRanges,
    // readFileRange, getFileSize), never whole. Its other reads (a remux's samples) go through ffmpeg in JS.
    override suspend fun openRanges(path: String): FileRanges =
        pickedFile(path)?.let(::FileSlices) ?: super.openRanges(path)

    override fun getFileSize(path: String): Long = pickedFile(path)?.let { size(it).toLong() } ?: super.getFileSize(path)

    override suspend fun readFileRange(path: String, offset: Long, length: Int): ByteArray =
        pickedFile(path)?.let { FileSlices(it).read(offset, length) } ?: super.readFileRange(path, offset, length)
}

private class FileSlices(private val file: JsAny) : FileRanges {
    override suspend fun read(offset: Long, length: Int): ByteArray =
        jsUint8ArrayToByteArray(slice(file, offset.toDouble(), (offset + length).toDouble()).await())

    override suspend fun size(): Long = size(file).toLong()
}

private fun slice(file: JsAny, start: Double, end: Double): Promise<JsAny> =
    js("file.slice(start, end).arrayBuffer().then(function (b) { return new Uint8Array(b); })")

private fun size(file: JsAny): Double = js("file.size")
