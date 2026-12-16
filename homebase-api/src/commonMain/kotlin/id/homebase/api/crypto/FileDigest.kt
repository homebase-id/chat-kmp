package id.homebase.api.crypto

import id.homebase.api.file.FileOperationsProvider
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onEach
import co.touchlab.kermit.Logger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.uuid.Uuid

/** BLAKE3 of the file at [path], read as a stream; [onChunk] sees each chunk as it is hashed. */
suspend fun FileOperationsProvider.blake3Digest(path: String, onChunk: (ByteArray) -> Unit = {}): ByteArray {
    val hasher = Blake3Hasher()
    readFileAsFlow(path).hashedBy(hasher).onEach(onChunk).collect()
    return hasher.digest()
}

/** A picked file's source hash (UPLOADS.md 3.8): its Photos ID, as backup gives a one-part asset; null when it can't be read, as it's optional. */
suspend fun FileOperationsProvider.sourceHashOrNull(path: String): Uuid? =
    try {
        PhotoUniqueId.fromContentDigests(listOf(blake3Digest(path)))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(tag = "SourceHash", throwable = e) { "no source hash for a picked file" }
        null
    }
