package id.homebase.api.client.drives.files

import id.homebase.api.client.ClientException
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.reactions.DriveFileGroupReactionProvider
import id.homebase.api.client.drives.shares.ShareRequest
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.peer.PeerDriveUploadProvider
import id.homebase.api.client.profile.FakeFileOperationsProvider
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.createInMemoryDatabase
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.AppClients
import id.homebase.api.client.UnauthorizedException
import id.homebase.api.sync.database.classifyPermanentFailure
import id.homebase.api.youauth.AppNotSignedIn
import id.homebase.api.youauth.UnknownApp
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

// A row a mini-app queued goes out with that app's own token, never this app's; any other row with this app's.
class AppOutboxRowTest {
    private val frodo = OdinId("frodo.dotyou.cloud")
    private val driveId = Uuid.random()
    private val chat = CredentialsManager()
    private val location = AppSession("location")
    private val dbm = DatabaseManager({ createInMemoryDatabase() })
    private val tokensSent = mutableListOf<String?>()

    @AfterTest
    fun tearDown() = dbm.close()

    private val fileOps = FakeFileOperationsProvider()

    private var locationRefused = false

    private val http = HttpClient(MockEngine { request ->
        val token = request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        // The app's key read: a drive that isn't zero knowledge, so the upload itself goes out.
        if (request.url.encodedPath.endsWith("/auth/context")) {
            return@MockEngine respond("""{"caller":{"securityLevel":"app"},"permissionContext":{"permissionGroups":[]}}""", headers = json)
        }
        tokensSent += token
        if (locationRefused && token == "location-token") return@MockEngine respond("""{"title":"Unauthorized"}""", HttpStatusCode.Unauthorized, json)
        // Refused, so the test needs no server answer to a create: only who sent it matters here.
        respond("""{"status":400,"title":"refused","extensions":{"errorCode":"ArgumentError"}}""", HttpStatusCode.BadRequest, json)
    })

    private val cache = DriveFileProviderCached(http, chat, fileOps)

    private val uploader = DriveOutboxUploader(
        driveUploadProvider = DriveUploadProvider(http, chat, fileOps),
        fileProvider = DriveFileProvider(http, chat, cache),
        operationsProvider = DriveFileOperationsProvider(http, chat),
        reactionProvider = DriveFileGroupReactionProvider(http, chat),
        databaseManager = dbm,
        credentialsManager = chat,
        peerUploadProvider = PeerDriveUploadProvider(http, chat, fileOps),
        fileHttpProvider = DriveFileHttpProvider(http, chat),
        apps = AppClients(mapOf("location" to AppClient(location, http, fileOps, cache))),
    )

    private suspend fun signIn() {
        chat.setActiveCredentials(ApiCredentials.create(frodo, "chat-token", SecureByteArray(ByteArray(16))))
        location.show(AppSignIns(frodo, mapOf("location" to AppSignIn("location-token", Base64.encode(ByteArray(16) { 7 }), Base64.encode(ByteArray(16) { 9 })))))
    }

    private suspend fun row(app: String?): Outbox {
        val request = UploadFileRequest(
            driveId = driveId,
            keyHeader = KeyHeader.newRandom16(),
            metadata = UploadFileMetadata(allowDistribution = false, isEncrypted = false, appData = UploadAppFileMetaData(uniqueId = Uuid.random(), fileType = 5610, content = "{}")),
            app = app,
        )
        return Outbox(
            rowId = 1L, driveId = driveId, uniqueId = request.metadata.appData.uniqueId!!, dependencyUniqueId = null, priority = 0L,
            lastAttempt = 0L, nextRunTime = 0L, checkOutCount = 1L, checkOutStamp = 1L,
            uploadType = DriveOutboxUploader.UploadNewFile,
            json = OdinSystemSerializer.serialize(request).encodeToByteArray(),
            files = null,
        )
    }

    @Test
    fun anAppsRowGoesWithItsOwnTokenAndAnyOtherWithThisAppsOwn() = runTest {
        signIn()

        assertFailsWith<ClientException> { uploader.upload(row(app = "location"), EventBus()) }
        assertFailsWith<ClientException> { uploader.upload(row(app = null), EventBus()) }

        assertEquals<List<String?>>(
            listOf(location.credentials.getActiveCredentials()!!.clientAccessToken, chat.getActiveCredentials()!!.clientAccessToken),
            tokensSent,
        )
    }

    @Test
    fun aRefusedTokenSignsTheAppOutHereSoItsRowsWait() = runTest {
        signIn()
        locationRefused = true

        val refused = assertFailsWith<AppNotSignedIn>("waits uncharged at once") { uploader.upload(row(app = "location"), EventBus()) }
        assertTrue(refused.cause is UnauthorizedException)

        assertFalse(location.signedIn)
        assertFailsWith<AppNotSignedIn> { uploader.upload(row(app = "location"), EventBus()) }
    }

    @Test
    fun aRowForAnAppThisVersionDoesntNameIsDroppedNotRetried() = runTest {
        signIn()

        val unknown = assertFailsWith<UnknownApp> { uploader.upload(row(app = "nobody"), EventBus()) }
        assertNotNull(classifyPermanentFailure(unknown))
        assertFailsWith<ClientException> { uploader.upload(row(app = "LOCATION"), EventBus()) }
    }

    @Test
    fun anAppsRowWaitsWhileThatAppIsntSignedIn() = runTest {
        chat.setActiveCredentials(ApiCredentials.create(frodo, "chat-token", SecureByteArray(ByteArray(16))))

        assertFailsWith<AppNotSignedIn> { uploader.upload(row(app = "location"), EventBus()) }
        assertEquals(emptyList<String?>(), tokensSent, "never sent with this app's token instead")
    }

    @Test
    fun aRowQueuedBeforeRowsNamedTheirAppIsThisAppsAndARowKeepsItsShares() {
        val written = UploadFileRequest(
            driveId = driveId,
            keyHeader = KeyHeader.newRandom16(),
            metadata = UploadFileMetadata(allowDistribution = false, isEncrypted = false, appData = UploadAppFileMetaData(fileType = 5610)),
        )
        val older = JsonObject(Json.parseToJsonElement(OdinSystemSerializer.serialize(written)).jsonObject - "app").toString()
        assertNull(OdinSystemSerializer.deserialize<UploadFileRequest>(older).app)

        val share = ShareRequest(Uuid.random(), Uuid.random(), permissions = 1, lockedFileKey = ByteArray(45) { 3 })
        val gtid = Uuid.random()
        val queued = UploadFileRequest(
            driveId = driveId,
            keyHeader = KeyHeader.newRandom16(),
            metadata = UploadFileMetadata(allowDistribution = false, isEncrypted = false, appData = UploadAppFileMetaData(fileType = 5610)),
            shares = listOf(share),
            globalTransitId = gtid,
            app = "location",
        )
        val read = OdinSystemSerializer.deserialize<UploadFileRequest>(OdinSystemSerializer.serialize(queued))
        assertEquals("location", read.app)
        assertEquals(gtid, read.globalTransitId)
        assertEquals(listOf(share.circleId), read.shares?.map { it.circleId })
    }
}
