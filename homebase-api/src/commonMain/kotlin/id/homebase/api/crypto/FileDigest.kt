package id.homebase.api.crypto

import id.homebase.api.file.FileOperationsProvider
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onEach

/** BLAKE3 of the file at [path], read as a stream; [onChunk] sees each chunk as it is hashed. */
suspend fun FileOperationsProvider.blake3Digest(path: String, onChunk: (ByteArray) -> Unit = {}): ByteArray {
    val hasher = Blake3Hasher()
    readFileAsFlow(path).onEach {
        hasher.update(it)
        onChunk(it)
    }.collect()
    return hasher.digest()
}
