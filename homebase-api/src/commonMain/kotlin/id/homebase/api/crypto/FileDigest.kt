package id.homebase.api.crypto

import id.homebase.api.file.FileOperationsProvider
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onEach
import kotlin.uuid.Uuid

/** BLAKE3 of the file at [path], read as a stream; [onChunk] sees each chunk as it is hashed. */
suspend fun FileOperationsProvider.blake3Digest(path: String, onChunk: (ByteArray) -> Unit = {}): ByteArray {
    val hasher = Blake3Hasher()
    readFileAsFlow(path).hashedBy(hasher).onEach(onChunk).collect()
    return hasher.digest()
}

/** A picked file's source hash (UPLOADS.md 3.8): its Photos ID, as backup gives a one-part asset. */
suspend fun FileOperationsProvider.sourceHashOf(path: String): Uuid = PhotoUniqueId.fromContentDigests(listOf(blake3Digest(path)))
