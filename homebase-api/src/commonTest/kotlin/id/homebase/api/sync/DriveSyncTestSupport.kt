package id.homebase.api.sync

import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.uuid.Uuid

/** What a request said, from an app whose shared secret is 16 zero bytes. */
internal suspend inline fun <reified T> HttpRequestData.sent(): T =
    OdinSystemSerializer.deserialize(CryptoHelper.decryptContentAsString(body.toByteArray().decodeToString(), ByteArray(16)))

internal fun freshStart(vararg fileTypes: Int) = DriveSyncPolicy.FreshStart(
    first = FileQueryParams(fileType = fileTypes.toList()),
    startingPoint = { null },
    stopsAtStartingPoint = false,
    neverLeftOut = FileQueryParams(dataType = listOf(202)),
    neverLeftOutSince = UnixTimeUtc.ZeroTime,
    onNewestWritten = { _, _, _ -> },
)

/** Signed in with the shared secret [sent] reads requests by. */
internal suspend fun buildCredentials(): CredentialsManager {
    val credentialsManager = CredentialsManager()
    credentialsManager.setActiveCredentials(
        ApiCredentials.create(
            domain = OdinId("test.homebase.id"),
            clientAccessToken = "fake-token",
            sharedSecret = SecureByteArray(ByteArray(16)),
        )
    )
    return credentialsManager
}

/** Its requests never return unless [mockEngine] answers them. */
internal fun buildManager(
    db: DatabaseManager,
    credentialsManager: CredentialsManager,
    eventBus: EventBus,
    scope: CoroutineScope,
    mandatoryDrives: Map<Uuid, String> = emptyMap(),
    mockEngine: MockEngine = MockEngine { awaitCancellation() },
    collectionHead: List<Uuid> = emptyList(),
    driveSyncPolicies: Map<Uuid, DriveSyncPolicy> = emptyMap(),
    appQuery: (Uuid) -> DriveQueryProvider? = { null },
    appSignedIn: (Uuid) -> Boolean = { true },
    syncedOnceOpened: Set<Uuid> = emptySet(),
    firstLoadOf: Uuid? = null,
    firstLoadAlso: Set<Uuid> = emptySet(),
) = DriveSyncManager(
    driveQueryProvider = DriveQueryProvider(HttpClient(mockEngine), credentialsManager),
    credentialsManager = credentialsManager,
    eventBus = eventBus,
    scope = scope,
    databaseManager = db,
    mandatoryDrives = mandatoryDrives,
    driveSyncPolicies = driveSyncPolicies,
    collectionHead = collectionHead,
    appQuery = appQuery,
    appSignedIn = appSignedIn,
    syncedOnceOpened = syncedOnceOpened,
    firstLoadOf = firstLoadOf,
    firstLoadAlso = firstLoadAlso,
)

internal fun isCollectionPath(request: HttpRequestData) =
    request.url.encodedPath == "/api/v2/drives/query-batch-collection"

internal fun sectionJson(
    name: String,
    status: String = "ok",
    invalidDrive: Boolean = false,
    cursorState: String? = null,
    hasMoreRows: Boolean = false,
): String {
    val cursor = cursorState?.let {
        "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    } ?: "null"
    return """{"name":"$name","invalidDrive":$invalidDrive,"status":"$status","queryTime":0,""" +
        """"includeMetadataHeader":false,"cursorState":$cursor,"searchResults":[],""" +
        """"hasMoreRows":$hasMoreRows}"""
}

internal fun collectionBody(vararg sections: String) =
    """{"results":[${sections.joinToString(",")}]}"""

/** Plaintext query-batch response with no rows. Not an {iv,data} envelope, so the client returns it as-is without attempting decryption. */
internal fun emptyOkBody(cursorState: String? = null, hasMoreRows: Boolean = false): String {
    val cursor = cursorState?.let {
        "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    } ?: "null"
    return """{"name":null,"invalidDrive":false,"queryTime":0,"includeMetadataHeader":false,""" +
        """"cursorState":$cursor,"searchResults":[],"hasMoreRows":$hasMoreRows}"""
}

// The mock engine answers on its own thread: virtual time doesn't wait for it.
internal suspend fun <T> realWait(block: suspend () -> T): T = withContext(Dispatchers.Default) { withTimeout(10_000) { block() } }
