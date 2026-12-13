package id.homebase.api.client.payload

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileHttpProvider
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.peer.PeerFileByGlobalTransitProvider
import id.homebase.api.client.profile.FakeFileOperationsProvider
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.file.FileOperationsProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.uuid.Uuid

internal suspend fun signedInCredentials() = CredentialsManager().apply {
    setActiveCredentials(ApiCredentials.create(OdinId("frodo.dotyou.cloud"), "token", SecureByteArray(ByteArray(16) { 5 })))
}

/** A real PayloadReader over [http], with its own disk cache under [fileOps]. */
internal fun payloadReaderOver(
    http: HttpClient,
    credentials: CredentialsManager,
    fileOps: FileOperationsProvider,
    appFiles: (Uuid) -> DriveFileProvider? = { null },
): PayloadReader {
    val cached = DriveFileProviderCached(http, credentials, fileOps)
    return PayloadReader(
        DriveFileProvider(http, credentials, cached),
        PeerFileByGlobalTransitProvider(http, credentials, DriveFileHttpProvider(http, credentials), cached),
        fileOps,
        appFiles,
    )
}

/**
 * A signed-in PayloadReader over a server holding [stored] from byte [storedFrom] of a payload, answering ranged reads
 * as odin-core does, with its disk cache under [cacheDir]. Nothing before [storedFrom] may be asked for.
 */
internal suspend fun payloadReaderServing(stored: ByteArray, cacheDir: String, storedFrom: Long = 0, encrypted: Boolean = true): PayloadReader {
    val size = storedFrom + stored.size
    val credentials = signedInCredentials()
    val http = HttpClient(MockEngine { request ->
        // Every ranged route takes a start and a length in its path; 0 is odin-core's "to the end".
        val (start, length) = request.url.encodedPath.split("/").takeLast(2).map { it.toLong() }
        check(request.headers[HttpHeaders.Range] == null) { "a segment is read by its route, not widened by a Range header" }
        val end = if (length == 0L) size else minOf(start + length, size)
        check(start >= storedFrom) { "read from $start, before the stored bytes at $storedFrom" }
        val body = stored.copyOfRange((start - storedFrom).toInt(), (end - storedFrom).toInt())
        respond(
            body,
            HttpStatusCode.PartialContent,
            headersOf(
                "payloadencrypted" to listOf("$encrypted"),
                HttpHeaders.ContentLength to listOf("${body.size}"),
                HttpHeaders.ContentRange to listOf("bytes $start-${end - 1}/$size"),
            ),
        )
    })
    return payloadReaderOver(http, credentials, FakeFileOperationsProvider(cacheDir))
}
