package id.homebase.api.client.drives.files

import id.homebase.api.client.drives.files.reactions.SetReactionsOutboxRequest
import id.homebase.api.client.drives.files.reactions.PeerReactionTarget
import id.homebase.api.client.drives.upload.TransitOptions
import id.homebase.api.client.drives.files.reactions.ToggleReactionOutboxRequest
import id.homebase.api.client.drives.upload.TagUntouchedFileOutboxRequest
import id.homebase.api.youauth.HomebaseApp
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.ClientException
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.upload.UpdateManifest
import id.homebase.api.client.drives.upload.UpdateLocale
import id.homebase.api.client.drives.upload.FileUpdateInstructionSet
import id.homebase.api.client.drives.upload.UpdateFileByUniqueIdRequest
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.ServerFile
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.CryptoHelper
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

// A row a mini-app queued goes out with that app's own token, never this app's; any other row with this app's.
class AppOutboxRowTest {
    private val frodo = OdinId("frodo.dotyou.cloud")
    private val sam = OdinId("sam.dotyou.cloud")
    private val driveId = Uuid.random()
    private val chat = CredentialsManager()
    private val locationDrive = TargetDrive(Uuid.random(), Uuid.random())
    private val location = AppSession(HomebaseApp("location", Uuid.random(), listOf(locationDrive)))
    private val dbm = DatabaseManager({ createInMemoryDatabase() })
    private val tokensSent = mutableListOf<String?>()

    @AfterTest
    fun tearDown() = dbm.close()

    private val fileOps = FakeFileOperationsProvider()

    private var locationRefused = false
    private var signedOutDuringSend = false
    // The create lands as already there, so it's sent again as an update.
    private var alreadyThere = false
    private val calls = mutableListOf<Pair<String, String?>>()

    private val http = HttpClient(MockEngine { request ->
        val token = request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")
        val path = request.url.encodedPath
        val json = headersOf(HttpHeaders.ContentType, "application/json")
        // The app's key read: a drive that isn't zero knowledge, so the upload itself goes out.
        if (path.endsWith("/auth/context")) {
            return@MockEngine respond("""{"caller":{"securityLevel":"app"},"permissionContext":{"permissionGroups":[]}}""", headers = json)
        }
        tokensSent += token
        calls += "${request.method.value} ${path.substringAfterLast("/drives/").substringAfter("/")}" to token
        if (signedOutDuringSend) location.show(null)
        if (locationRefused && token == "location-token") return@MockEngine respond("""{"title":"Unauthorized"}""", HttpStatusCode.Unauthorized, json)
        if (alreadyThere && request.method.value == "POST" && path.endsWith("/files")) {
            return@MockEngine respond("""{"status":400,"title":"exists","extensions":{"errorCode":"ExistingFileWithUniqueId"}}""", HttpStatusCode.BadRequest, json)
        }
        if (alreadyThere && request.method.value == "GET" && "/by-uid/" in path) return@MockEngine respond(serverHeader(), headers = json)
        // Refused, so the test needs no server answer to a create: only who sent it matters here.
        respond("""{"status":400,"title":"refused","extensions":{"errorCode":"ArgumentError"}}""", HttpStatusCode.BadRequest, json)
    })

    private val locationSecret = ByteArray(16) { 7 }

    // The file the create found already there, as the server sends it to the Location token.
    private suspend fun serverHeader(): String {
        val file = ServerFile(
            fileId = Uuid.random(),
            driveId = driveId,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            sharedSecretEncryptedKeyHeader = EncryptedKeyHeader.empty(),
            fileMetadata = FileMetadata(isEncrypted = false, appData = AppFileMetaData(fileType = 5610, content = "{}"), versionTag = Uuid.random()),
            serverMetadata = ServerMetadata(),
        )
        return OdinSystemSerializer.serialize(CryptoHelper.encryptData(OdinSystemSerializer.serialize(file), locationSecret))
    }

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
        location.show(AppSignIns(frodo, mapOf("location" to AppSignIn("location-token", Base64.encode(locationSecret), Base64.encode(ByteArray(16) { 9 })))))
    }

    private suspend fun row(app: String?, drive: Uuid = driveId): Outbox {
        val request = UploadFileRequest(
            driveId = drive,
            keyHeader = KeyHeader.newRandom16(),
            metadata = UploadFileMetadata(allowDistribution = false, isEncrypted = false, appData = UploadAppFileMetaData(uniqueId = Uuid.random(), fileType = 5610, content = "{}")),
            app = app,
        )
        return opRow(DriveOutboxUploader.UploadNewFile, request, drive, request.metadata.appData.uniqueId!!)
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

    // A row naming no app on an app's own drive, as rows queued before rows named their app.
    @Test
    fun aRowOnAnAppsDriveGoesOnThatAppsTokenAndWaitsWhileItsSignedOut() = runTest {
        assertFailsWith<AppNotSignedIn> { uploader.upload(row(app = null, drive = locationDrive.alias), EventBus()) }
        assertTrue(tokensSent.isEmpty(), "nothing on Chat's token while Location is signed out")

        signIn()
        assertFailsWith<ClientException> { uploader.upload(row(app = null, drive = locationDrive.alias), EventBus()) }
        assertEquals<List<String?>>(listOf(location.credentials.getActiveCredentials()!!.clientAccessToken), tokensSent)
    }

    // Signing the app out is its own sign-in's call: the row waits, uncharged, and the app stays as it was.
    @Test
    fun aRefusedTokenMakesTheRowWaitWithoutSigningTheAppOut() = runTest {
        signIn()
        locationRefused = true

        val refused = assertFailsWith<AppNotSignedIn> { uploader.upload(row(app = "location"), EventBus()) }

        assertTrue(refused.cause is UnauthorizedException)
        assertTrue(location.signedIn)
    }

    @Test
    fun anAppSignedOutDuringTheSendMakesTheRowWait() = runTest {
        signIn()
        signedOutDuringSend = true

        assertFailsWith<AppNotSignedIn> { uploader.upload(row(app = "location"), EventBus()) }
    }

    @Test
    fun aCreateAlreadyThereIsReadAndUpdatedOnTheAppsOwnToken() = runTest {
        signIn()
        alreadyThere = true

        assertFailsWith<ClientException> { uploader.upload(row(app = "location"), EventBus()) }

        assertEquals(listOf("location-token"), calls.map { it.second }.distinct(), "every step: ${calls.map { it.first }}")
        assertTrue(calls.any { "by-uid" in it.first }, "the header was read")
        assertTrue(calls.size >= 3, "and the update sent: ${calls.map { it.first }}")
    }

    @Test
    fun anUpdateRowGoesOnTheAppsOwnToken() = runTest {
        signIn()
        val uniqueId = Uuid.random()
        val update = UpdateFileByUniqueIdRequest(
            driveId = driveId,
            uniqueId = uniqueId,
            keyHeader = KeyHeader.newRandom16(),
            instructions = FileUpdateInstructionSet(transferIv = ByteArray(16), locale = UpdateLocale.Local, recipients = emptyList(), manifest = UpdateManifest.build(null, null, null, generatePayloadIv = false)),
            metadata = UploadFileMetadata(allowDistribution = false, isEncrypted = false, appData = UploadAppFileMetaData(uniqueId = uniqueId, fileType = 5610, content = "{}"), versionTag = Uuid.random()),
            app = "location",
        )
        val row = opRow(DriveOutboxUploader.UpdateFile, update, driveId, uniqueId)

        assertFailsWith<ClientException> { uploader.upload(row, EventBus()) }
        assertEquals<List<String?>>(listOf("location-token"), tokensSent)
    }

    private inline fun <reified T> opRow(type: Long, request: T, drive: Uuid = locationDrive.alias, uniqueId: Uuid = Uuid.random()) = Outbox(
        rowId = 1L, driveId = drive, uniqueId = uniqueId, dependencyUniqueId = null, priority = 0L,
        lastAttempt = 0L, nextRunTime = 0L, checkOutCount = 1L, checkOutStamp = 1L,
        uploadType = type,
        json = OdinSystemSerializer.serialize(request).encodeToByteArray(),
        files = null,
    )

    // Not only creates and updates: whatever is queued for an app's drive goes on that app's token.
    private val opRowsOnLocationsDrive = run {
        val drive = locationDrive.alias
        val file = Uuid.random()
        listOf(
            opRow(DriveOutboxUploader.DeleteFile, DeleteLocalFilesByFileIdRequest(drive, listOf(file))),
            opRow(DriveOutboxUploader.DeleteFile, DeleteLocalFilesByFileIdRequest(drive, listOf(file), hardDelete = true)),
            opRow(DriveOutboxUploader.ToggleReaction, ToggleReactionOutboxRequest(drive, file, "{}", emptyList())),
            opRow(DriveOutboxUploader.SetReactions, SetReactionsOutboxRequest(drive, file, add = listOf("{}"), remove = listOf("{}"), recipients = emptyList())),
            opRow(DriveOutboxUploader.DeleteFilesByGroupId, DeleteFilesByGroupIdOutboxRequest(drive, listOf(Uuid.random()))),
            opRow(DriveOutboxUploader.TagUntouchedFile, TagUntouchedFileOutboxRequest(drive, file, listOf(Uuid.random()))),
        )
    }

    @Test
    fun everyKindOfRowOnAnAppsDriveGoesOnThatAppsToken() = runTest {
        signIn()

        for (row in opRowsOnLocationsDrive) {
            tokensSent.clear()
            runCatching { uploader.upload(row, EventBus()) }
            assertTrue(tokensSent.isNotEmpty(), "type ${row.uploadType} sent nothing")
            assertEquals(listOf<String?>("location-token"), tokensSent.distinct(), "type ${row.uploadType}")
        }
    }

    @Test
    fun everyKindOfRowOnAnAppsDriveWaitsWhileThatAppIsSignedOut() = runTest {
        chat.setActiveCredentials(ApiCredentials.create(frodo, "chat-token", SecureByteArray(ByteArray(16))))

        for (row in opRowsOnLocationsDrive) {
            assertFailsWith<AppNotSignedIn>("type ${row.uploadType}") { uploader.upload(row, EventBus()) }
        }
        assertTrue(tokensSent.isEmpty(), "nothing on Chat's token instead: $tokensSent")
    }

    // Over peer the row names the drive there, which has our drive's alias: only the app it names sends it.
    private fun peerRow(app: String?): Outbox {
        val request = UploadFileRequest(
            driveId = locationDrive.alias,
            keyHeader = KeyHeader.newRandom16(),
            metadata = UploadFileMetadata(allowDistribution = true, isEncrypted = false, appData = UploadAppFileMetaData(uniqueId = Uuid.random(), fileType = 5610, content = "{}")),
            transitOptions = TransitOptions(recipients = listOf(sam), remoteTargetDrive = locationDrive),
            app = app,
        )
        return opRow(DriveOutboxUploader.UploadNewFileOverPeer, request, locationDrive.alias, request.metadata.appData.uniqueId!!)
    }

    private fun peerReactionRow(app: String?) = opRow(
        DriveOutboxUploader.SetReactions,
        SetReactionsOutboxRequest(
            locationDrive.alias, Uuid.random(), add = listOf("{}"), remove = emptyList(), recipients = emptyList(),
            peer = PeerReactionTarget(sam, locationDrive.alias, Uuid.random()), app = app,
        ),
    )

    @Test
    fun aSendToAnotherIdentityGoesOnlyWithTheAppItNames() = runTest {
        signIn()

        for (named in listOf(peerRow(app = "location"), peerReactionRow(app = "location"))) {
            tokensSent.clear()
            runCatching { uploader.upload(named, EventBus()) }
            assertTrue(tokensSent.isNotEmpty(), "type ${named.uploadType} sent nothing")
            assertEquals(listOf<String?>("location-token"), tokensSent.distinct(), "type ${named.uploadType}")
        }
        // Naming none, it's this app's, though our drive by that alias is Location's.
        for (unnamed in listOf(peerRow(app = null), peerReactionRow(app = null))) {
            tokensSent.clear()
            runCatching { uploader.upload(unnamed, EventBus()) }
            assertEquals(listOf<String?>("chat-token"), tokensSent.distinct(), "type ${unnamed.uploadType}")
        }
    }

    @Test
    fun aSendToAnotherIdentityNamingAnAppWaitsWhileItsSignedOut() = runTest {
        chat.setActiveCredentials(ApiCredentials.create(frodo, "chat-token", SecureByteArray(ByteArray(16))))

        assertFailsWith<AppNotSignedIn> { uploader.upload(peerRow(app = "location"), EventBus()) }
        assertFailsWith<AppNotSignedIn> { uploader.upload(peerReactionRow(app = "location"), EventBus()) }
        assertTrue(tokensSent.isEmpty(), "nothing on Chat's token instead: $tokensSent")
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
