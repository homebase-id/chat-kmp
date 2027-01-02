package id.homebase.core.ui.screens.filesync

import id.homebase.api.youauth.ZkKeyStore
import id.homebase.api.youauth.DriveKeys
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.AppSession
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.core.filesync.FilesyncProtocol
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.connections.CircleShareKeyProvider
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.contacts.ContactKeys
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.core.feed.newInMemoryJdbcDriver
import id.homebase.api.client.KeyHeader
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.AesCbc
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.storage.KeyValueStore
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.forms.InputProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64

// Byte for byte: ISO-8859-1 maps every byte to one char and back.
internal fun multipart(body: ByteArray, request: HttpRequestData): Map<String, ByteArray> {
    val boundary = request.body.contentType!!.parameter("boundary")!!
    return String(body, Charsets.ISO_8859_1).split("--$boundary").mapNotNull { part ->
        val name = Regex("name=\"([^\"]+)\"").find(part.substringBefore("\r\n\r\n"))?.groupValues?.get(1) ?: return@mapNotNull null
        name to part.substringAfter("\r\n\r\n").removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1)
    }.toMap()
}

/** An upload's descriptor (encryptedKeyHeader, fileMetadata), opened with the app's shared [secret] and the request's transfer IV. */
internal suspend fun uploadDescriptor(body: ByteArray, request: HttpRequestData, secret: ByteArray): JsonObject {
    val parts = multipart(body, request)
    val transferIv = Base64.decode(Json.parseToJsonElement(parts.getValue("instructions").decodeToString()).jsonObject["transferIv"]!!.jsonPrimitive.content)
    return Json.parseToJsonElement(AesCbc.decrypt(parts.getValue("metadata"), secret, transferIv).decodeToString()).jsonObject
}

/** The key a file was sent under, its [header] opened with the app's shared [secret]. */
internal suspend fun sentKey(header: JsonElement, secret: ByteArray): KeyHeader =
    OdinSystemSerializer.json.decodeFromJsonElement(EncryptedKeyHeader.serializer(), header).decryptAesToKeyHeader(SecureByteArray(secret.copyOf()))

internal fun filesyncSharing(
    http: HttpClient,
    credentials: CredentialsManager,
    session: AppSession = AppSession(FilesyncProtocol.App),
    upload: DriveUploadProvider = DriveUploadProvider(http, session.credentials, NoFiles),
    driveKeys: DriveKeys = ZkKeyStore,
) =
    // As in the app: Drive's own drive on Drive's sign-in, connections and another identity's drive on Chat's.
    FilesyncSharing(
        AppClient(session, http, NoFiles, DriveFileProviderCached(http, session.credentials, NoFiles)),
        ConnectionNetworkProvider(http, credentials), CircleShareKeyProvider(http, credentials),
        ContactKeys(http, credentials, DatabaseManager({ newInMemoryJdbcDriver() })), DriveQueryProvider(http, credentials),
        DriveQueryProvider(http, session.credentials, driveKeys), upload, driveKeys,
    )

internal class MemoryStore(val values: MutableMap<String, String> = mutableMapOf()) : KeyValueStore {
    override fun get(key: String) = values[key]
    override fun put(key: String, value: String) { values[key] = value }
    override fun remove(key: String) { values.remove(key) }
}

internal object NoFiles : FileOperationsProvider {
    override fun getCacheDirectory() = ""
    override fun openFileInput(path: String): InputProvider = error("not used")
    override suspend fun readFileBytes(path: String): ByteArray = error("not used")
    override fun deleteTempFile(path: String) = false
    override fun getFileSize(path: String) = 0L
    override suspend fun writeBytesToTempFile(bytes: ByteArray, prefix: String, suffix: String): String = error("not used")
    override suspend fun writeBytesToShareOutboundFile(bytes: ByteArray, suffix: String): String = error("not used")
    override suspend fun writeStream(path: String, data: Flow<ByteArray>) = error("not used")
}
