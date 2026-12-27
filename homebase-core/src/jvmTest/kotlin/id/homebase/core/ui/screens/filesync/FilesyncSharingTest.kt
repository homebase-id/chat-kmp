package id.homebase.core.ui.screens.filesync

import id.homebase.api.client.contacts.SealWait
import id.homebase.api.youauth.DriveKeys
import id.homebase.api.youauth.AppSession
import id.homebase.api.client.connections.EnrollmentOutcome
import id.homebase.api.client.ClientException
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.ServerException
import id.homebase.api.client.UnauthorizedException
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.ServerFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.PayloadHash
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.crypto.ShareKeys
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.DrivePermissionsSerializer
import id.homebase.core.config.filesyncLabeledDrive
import id.homebase.core.config.filesyncAppRegistration
import id.homebase.core.filesync.FilesyncProtocol
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.headersOf
import id.homebase.api.client.drives.shares.ShareRow
import id.homebase.api.youauth.DrivePermissionSet
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableStateFlow
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns

class FilesyncSharingTest {

    private val frodo = OdinId("frodo.test")
    private val sam = OdinId("sam.test")
    private val toSam = FilesyncAudience.Person(sam)
    private val appSecret = ByteArray(16) { 1 }
    private val filesyncSecret = ByteArray(16) { 2 }
    private val filesyncAppKey = ByteArray(16) { 3 }
    private val recipientsCircle = Uuid.random()
    private val samsCircle = Uuid.random()
    private val editorsCircle = Uuid.random()
    private val file = FilesyncHandle(Uuid.random(), null, FilesyncProtocol.FileFileType, KeyHeader.newRandom16(), JsonObject(emptyMap()), null)

    // Sam's Filesync drive's write-only key: the pair odin-core's ClientLockedKeyHeaderVectorTests uses
    private val samsJwk =
        """{"kty":"EC","crv":"P-384","x":"yjx33dKI7M4I3IUdOl1Tdqf4mqLGyXnYEBg_Oo3B9_QjOxI1ol2usFU1t3FhnQ18","y":"FkGMeDRw4PJSFlCwESYb59Nltf3qE7Q5IXaUK2OiplW8aWP3oTWZQ5YZYdzJ7ReN"}"""
    private val samsPrivateKey = Base64.decode(
        "MIG2AgEAMBAGByqGSM49AgEGBSuBBAAiBIGeMIGbAgEBBDCZAel29rv0BgBwa7LGp4+tmSi5g4LlRzkW9/ZLQNgeVdrB44imUOGeaKmn1eiPZsShZANiAATKPHfd0ojszgjchR06XVN2p/iaosbJedgQGD86jcH39CM7EjWiXa6wVTW3cWGdDXwWQYx4NHDg8lIWULARJhvn02W1/eoTtDkhdpQrY6KmVbxpY/ehNZlDlhlh3MntF40="
    )

    private class Call(val request: HttpRequestData, val body: ByteArray) {
        val asFilesync get() = request.headers[HttpHeaders.Authorization] == "Bearer filesync-token"
        val path get() = request.url.encodedPath
    }

    private val sharedPages = ConcurrentLinkedQueue<String>()
    // The circles a "does it share anything" query finds nothing for; every other circle shares something.
    @Volatile private var nothingSharedWith = emptySet<Uuid>()
    @Volatile private var withdrawsRefusedFor = emptySet<Uuid>()
    @Volatile private var withdrawsTheServerFailsOn = emptySet<Uuid>()
    private val sharesAnythingFailures = AtomicInteger()
    @Volatile private var sharesAnythingFailsWith = io.ktor.http.HttpStatusCode.InternalServerError
    private val pageReadFailures = AtomicInteger()

    // The one circle a "does it share anything" query asks about: one record, shared with one circle.
    private suspend fun Call.sharesAnythingAsked(): Uuid? {
        val query = (decryptedOrNull(this) as? JsonObject)?.takeIf { asFilesync } ?: return null
        if (query["resultOptionsRequest"]?.jsonObject?.get("maxRecords")?.jsonPrimitive?.int != 1) return null
        return (query["queryParams"]?.jsonObject?.get("sharedWith") as? JsonArray)?.singleOrNull()?.let { Uuid.parse(it.jsonPrimitive.content) }
    }

    private fun sharedFile(
        name: String,
        sharedWith: Uuid?,
        permissions: String,
        uniqueId: Uuid = Uuid.random(),
        fileId: Uuid = Uuid.random(),
        expiresAt: Long? = null,
    ): String {
        val key = KeyHeader.newRandom16()
        val file = ServerFile(
            fileId = fileId,
            driveId = FilesyncProtocol.DriveAlias,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            sharedSecretEncryptedKeyHeader = runBlocking { EncryptedKeyHeader.encryptKeyHeaderAes(key, ByteArray(16) { 9 }, SecureByteArray(filesyncSecret)) },
            fileMetadata = FileMetadata(
                isEncrypted = true,
                appData = AppFileMetaData(
                    uniqueId = uniqueId,
                    groupId = FilesyncProtocol.RootNodeId,
                    fileType = FilesyncProtocol.FileFileType,
                    content = Base64.encode(runBlocking { key.encryptDataAes("""{"v":1,"name":"$name","size":5}""".encodeToByteArray()) }),
                ),
                payloads = listOf(PayloadDescriptor(key = FilesyncProtocol.PayloadKey, iv = Base64Bytes(ByteArray(16)), hash = PayloadHash("blake3", Base64Bytes(byteArrayOf(1)), Base64Bytes(byteArrayOf(2))))),
            ),
            serverMetadata = ServerMetadata(),
        )
        val shares = if (sharedWith == null) "[]" else """[{"circleId":"$sharedWith","permissions":"$permissions","expiresAt":${expiresAt ?: "null"},"created":1,"modified":1}]"""
        return OdinSystemSerializer.serialize(file).removeSuffix("}") + ""","shares":$shares}"""
    }

    // FilesyncSharing sends requests in parallel, so the mock engine records and counts from several threads at once.
    private val calls = CopyOnWriteArrayList<Call>()
    private var notReady = emptySet<String>()
    private var samGrantsWrite = true
    private var samUnreachable = false
    private var samHasFilesync = true
    private var frodoReviewedUs = true
    private var downPeers = emptySet<String>()
    private var collaborative = false
    private val markerConflicts = AtomicInteger()
    private val markerFileIds = mutableSetOf<Uuid>()
    private var filesyncRefused = false
    @Volatile private var storedShareKey: String? = null
    private val merry = OdinId("merry.test")
    private val groupCircle = Uuid.random()
    private var unsealed = listOf("sam.test")
    // What a sharer sealed to this identity, by circle.
    private val sealedForUs = mutableMapOf<Uuid, ByteArray>()
    private var refusedByAddMany = emptyList<String>()
    private var refusedBecause = "notAConnectedIdentity"
    private var alreadyMembers = emptyList<String>()
    private var depositedByAddMany = emptyList<String>()
    private var circles = """[{"circle":{"id":"$samsCircle","name":"sam.test","designation":"individual","appId":"${FilesyncProtocol.App.id}"},"members":["sam.test"]}]"""

    // The server's ceiling: a Write row on Sam's own circle only while the editors circle gives him Write, and on a
    // group's circle only while that circle grants Write itself.
    private var ceiling = false
    @Volatile private var editors = emptySet<String>()
    @Volatile private var groupWrites = false
    private var updatesRefusedFor = emptySet<Uuid>()
    private var groupDisabled = false
    private var groupName = "Hiking"
    // A second group, when a test needs one: whether its circle grants Write.
    private val otherGroup = Uuid.random()
    @Volatile private var otherGroupWrites: Boolean? = null
    private var revokesRefused = false
    private var afterCirclesRead: (() -> Unit)? = null
    private var rowsRefused = false
    private val rowsArrived = CompletableDeferred<Unit>()
    private var rowsLand = CompletableDeferred(Unit)
    @Volatile private var circlesRead = CompletableDeferred<Unit>()

    private val engine = MockEngine { request ->
        val call = Call(request, request.body.toByteArray()).also { calls += it }
        val path = call.path
        val body = when {
            ceiling && path.endsWith("/connections/circles/add-many") -> {
                val (circleId, added) = call.addedTo()
                val toEditors = circleId == editorsCircle.toString()
                val refused = if (toEditors) refusedByAddMany else emptyList()
                // As the server does: someone already in the circle is skipped, with no reason.
                val already = if (toEditors) added.filter { it in editors } else emptyList()
                if (toEditors) editorsAre(*(editors + added - refused.toSet()).toTypedArray())
                val outcomes = refused.map { outcome(it, "skipped", refusedBecause) } + already.map { outcome(it, "skipped") }
                """{"enrolled":${added.size - refused.size - already.size},"deposited":0,"skipped":${outcomes.size},"outcomes":[${outcomes.joinToString()}]}"""
            }
            ceiling && path.endsWith("/connections/circles/revoke") -> "{}".also {
                val (circleId, odinId) = call.revoked()
                if (circleId == editorsCircle.toString()) editorsAre(*(editors - odinId).toTypedArray())
            }
            ceiling && path.endsWith("/shares") && request.method != HttpMethod.Get -> {
                rowsArrived.complete(Unit)
                rowsLand.await()
                val rows = decrypted(call, filesyncSecret).jsonObject["shares"]!!.jsonArray.map { it.jsonObject }
                fun writeFor(circle: Uuid) = rows.any { it["circleId"]!!.jsonPrimitive.content == circle.toString() && it["permissions"]!!.jsonPrimitive.int and DrivePermission.Write.value != 0 }
                val samsWrite = writeFor(samsCircle)
                if (rowsRefused || samsWrite && "sam.test" !in editors) {
                    return@MockEngine respond("""{"title":"Individual circle's member isn't granted the drive","errorCode":"argumentError"}""", io.ktor.http.HttpStatusCode.BadRequest, json)
                }
                if (writeFor(groupCircle) && !groupWrites) {
                    return@MockEngine respond("""{"title":"Circle $groupCircle doesn't grant the drive Write, which a share asks","errorCode":"argumentError"}""", io.ktor.http.HttpStatusCode.BadRequest, json)
                }
                if (samsWrite) sharedPages += """{"searchResults":[${sharedFile("plan.pdf", samsCircle, "readWrite")}],"hasMoreRows":false}"""
                if (writeFor(groupCircle)) sharedPages += """{"searchResults":[${sharedFile("map.png", groupCircle, "readWrite")}],"hasMoreRows":false}"""
                "{}"
            }
            path.endsWith("/connections/circles/definitions/update") -> {
                val update = decrypted(call, filesyncSecret).jsonObject
                val id = Uuid.parse(update["id"]!!.jsonPrimitive.content)
                if (id in updatesRefusedFor) return@MockEngine respond("""{"title":"refused","errorCode":"argumentError"}""", io.ktor.http.HttpStatusCode.BadRequest, json)
                if (id == groupCircle) groupWrites = DrivePermission.Write in update.granted()
                if (id == otherGroup) otherGroupWrites = DrivePermission.Write in update.granted()
                editorsAre(*editors.toTypedArray())
                "{}"
            }
            revokesRefused && path.endsWith("/connections/circles/revoke") ->
                return@MockEngine respond("""{"title":"refused","errorCode":"argumentError"}""", io.ktor.http.HttpStatusCode.BadRequest, json)
            "/contacts/" in path && path.endsWith("/keys") -> return@MockEngine respond("""{"title":"Not found"}""", io.ktor.http.HttpStatusCode.NotFound, json)
            path.endsWith("/apps/filesync/drives/filesync/public-key") ->
                if (!samGrantsWrite) return@MockEngine respond("""{"title":"Write access is required"}""", io.ktor.http.HttpStatusCode.Forbidden, json)
                else if (samUnreachable) return@MockEngine respond("""{"title":"Failed while calling remote identity"}""", io.ktor.http.HttpStatusCode.BadRequest, json)
                else if (downPeers.any { "/peer/$it/" in path }) return@MockEngine respond("""{"title":"down"}""", io.ktor.http.HttpStatusCode.ServiceUnavailable, json)
                else if (collaborative) """{"publicKeyJwk":${Json.encodeToString(samsJwk)},"publicKeyCrc32":0,"isZeroKnowledge":true,"sharingModel":"collaborative"}"""
                else if (samHasFilesync && notReady.none { "/peer/$it/" in path }) """{"publicKeyJwk":${Json.encodeToString(samsJwk)},"publicKeyCrc32":0,"isZeroKnowledge":true,"sharingModel":"selectiveShare"}"""
                else return@MockEngine respond("""{"title":"no such drive","errorCode":"invalidDrive"}""", io.ktor.http.HttpStatusCode.BadRequest, json)
            path.endsWith("/connections/circles/create") ->
                when (decrypted(call, filesyncSecret).jsonObject["slug"]!!.jsonPrimitive.content) {
                    FilesyncProtocol.CircleSlug -> "\"$recipientsCircle\""
                    FilesyncSharing.individualSlug(sam) -> "\"$samsCircle\""
                    FilesyncProtocol.EditorsCircleSlug -> "\"$editorsCircle\""
                    else -> "\"$groupCircle\""
                }
            path.endsWith("/connections/circles/add-many") ->
                """{"enrolled":1,"deposited":0,"skipped":0,"outcomes":[${
                    (refusedByAddMany.map { outcome(it, "skipped", refusedBecause) } +
                        alreadyMembers.map { outcome(it, "skipped") } +
                        depositedByAddMany.map { outcome(it, "deposited") }).joinToString()
                }]}"""
            "/connections/circles/delete" in path || path.endsWith("/connections/circles/revoke") -> "{}"
            "/peer/" in path && path.endsWith("/share-key") ->
                if (frodoReviewedUs) """{"sealedKey":${sealedForUs.entries.firstOrNull { "/circles/${it.key}/" in path }?.let { "\"${Base64.encode(it.value)}\"" } ?: "null"}}"""
                else return@MockEngine respond("""{"title":"Not reviewed","errorCode":"notReviewedByOwner"}""", io.ktor.http.HttpStatusCode.Forbidden, json)
            path.endsWith("/share-key/unsealed-members") -> unsealed.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }
            path.endsWith("/share-key") && request.method == HttpMethod.Get -> """{"appKeyLockedShareKey":${storedShareKey?.let { "\"$it\"" } ?: "null"}}"""
            path.endsWith("/share-key") -> "{}".also { storedShareKey = decrypted(call, filesyncSecret).jsonObject["appKeyLockedShareKey"]!!.jsonPrimitive.content }
            path.endsWith("/share-key/members") || path.endsWith("/shares") -> "{}"
            "/shares/" in path && request.method == HttpMethod.Delete ->
                if (withdrawsRefusedFor.any { "/files/$it/" in path }) return@MockEngine respond("""{"title":"refused","errorCode":"argumentError"}""", io.ktor.http.HttpStatusCode.BadRequest, json)
                else if (withdrawsTheServerFailsOn.any { "/files/$it/" in path }) return@MockEngine respond("""{"title":"down"}""", io.ktor.http.HttpStatusCode.InternalServerError, json)
                else "{}"
            path.endsWith("/circles/with-members") -> {
                circlesRead.complete(Unit)
                if (filesyncRefused && call.asFilesync) return@MockEngine respond("""{"title":"Unauthorized"}""", io.ktor.http.HttpStatusCode.Unauthorized, json)
                circles.also { afterCirclesRead?.let { change -> afterCirclesRead = null; change() } }
            }
            path.endsWith("/query-batch") -> {
                val circle = call.sharesAnythingAsked()
                when {
                    circle == null ->
                        if (pageReadFailures.getAndDecrement() > 0) return@MockEngine respond("""{"title":"down"}""", io.ktor.http.HttpStatusCode.InternalServerError, json)
                        else sharedPages.poll() ?: NO_FILES
                    sharesAnythingFailures.getAndDecrement() > 0 -> return@MockEngine respond("""{"title":"failed"}""", sharesAnythingFailsWith, json)
                    circle in nothingSharedWith -> NO_FILES
                    else -> """{"searchResults":[${sharedFile("any.txt", null, "read")}],"hasMoreRows":false}"""
                }
            }
            path.endsWith("/files") -> """{"fileId":"${Uuid.random()}","driveId":"${SystemDriveConstants.transientTempDrive.alias}","newVersionTag":"${Uuid.random()}"}"""
            // Only a marker's in-place update is expected; any other PATCH falls through to "unexpected".
            request.method == HttpMethod.Patch && path.substringAfterLast('/').let { id -> markerFileIds.any { it.toString() == id } } ->
                if (markerConflicts.getAndDecrement() > 0) return@MockEngine respond("""{"title":"changed","errorCode":"versionTagMismatch"}""", io.ktor.http.HttpStatusCode.BadRequest, json)
                else """{"fileId":"${path.substringAfterLast('/')}","driveId":"${FilesyncProtocol.DriveAlias}","newVersionTag":"${Uuid.random()}"}"""
            path.endsWith("/drives/${FilesyncProtocol.DriveAlias}/files/soft-delete-batch") ->
                """{"results":[{"fileId":"${decrypted(call, filesyncSecret).jsonObject["files"]!!.jsonArray.single().jsonObject["fileId"]!!.jsonPrimitive.content}"}]}"""
            else -> error("unexpected ${request.method} $path")
        }
        respond(body, headers = json)
    }

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val appCredentials = CredentialsManager()
    private val http = HttpClient(engine)

    private val filesyncSession = AppSession(FilesyncProtocol.App)
    private val upload = DriveUploadProvider(http, filesyncSession.credentials, NoFiles)
    // Drive's own keys: Chat's store doesn't hold the Filesync drive's.
    private var writeOnlyKey: ByteArray? = null
    private var ownDrivePrivate = true
    private val driveKeys = object : DriveKeys {
        override suspend fun lockingKey(alias: Uuid): ByteArray? = null
        override suspend fun openingKey(alias: Uuid): ByteArray? = null
        override suspend fun sealedOpeningKey(alias: Uuid): ByteArray? = writeOnlyKey.takeIf { alias == FilesyncProtocol.DriveAlias }
        override suspend fun isZeroKnowledgeDrive(alias: Uuid) = ownDrivePrivate
    }
    private val sharing = filesyncSharing(http, appCredentials, filesyncSession, upload, driveKeys)

    @BeforeTest
    fun signIn() = runBlocking {
        appCredentials.setActiveCredentials(ApiCredentials.create(frodo, "app-token", SecureByteArray(appSecret)))
        filesyncSession.show(AppSignIns(frodo, mapOf("filesync" to AppSignIn("filesync-token", Base64.encode(filesyncSecret), Base64.encode(filesyncAppKey)))))
    }

    @AfterTest
    fun signOut() = runBlocking { filesyncSession.show(null) }

    @Test
    fun sharingAFileGivesSamACircleOfHisOwnWhoseKeyHeAloneCanOpenAndWritesNothingOnHisDrive() = runTest {
        assertEquals(FilesyncShared(samsCircle, waiting = emptyMap()), sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null))

        // Circles, their keys and shares are written as Filesync; the public key and the circle list are read as the app
        assertTrue(calls.filter { ("/connections/" in it.path && !it.path.endsWith("/with-members")) || it.path.endsWith("/shares") }.all { it.asFilesync })
        assertTrue(calls.filter { it.path.endsWith("/public-key") }.none { it.asFilesync })
        assertTrue(calls.none { it.path.endsWith("/files") }, "Sam's app keeps his marker, once he opens the chat message")

        val individual = calls.map { decryptedOrNull(it) }.single { it?.jsonObject?.get("designation")?.jsonPrimitive?.content == "individual" }!!.jsonObject
        assertEquals(FilesyncSharing.individualSlug(sam), individual["slug"]!!.jsonPrimitive.content)

        val circleKey = ShareKeys.openCircleKey(filesyncAppKey, Base64.decode(storedShareKey!!), samsCircle)
        val members = decrypted(calls.single { it.path.endsWith("/share-key/members") }, filesyncSecret).jsonObject
        assertEquals(storedShareKey, members["sealedFrom"]!!.jsonPrimitive.content)
        val samsCopy = Base64.decode(members["members"]!!.jsonArray.single().jsonObject["sealedKey"]!!.jsonPrimitive.content)
        assertContentEquals(circleKey, ShareKeys.unsealCircleKey(samsCopy, samsPrivateKey, samsCircle, sam))

        val share = decrypted(calls.single { it.path.endsWith("/shares") }, filesyncSecret).jsonObject["shares"]!!.jsonArray.single().jsonObject
        assertEquals(1 + 4 + 8, share["permissions"]!!.jsonPrimitive.int)
        val lockedFileKey = Base64.decode(share["lockedFileKey"]!!.jsonPrimitive.content)
        assertContentEquals(file.keyHeader.aesKey.toByteArray(), ShareKeys.openFileKey(circleKey, lockedFileKey, FilesyncProtocol.DriveAlias, file.fileId, null, samsCircle))
    }


    private val hiking get() = FilesyncAudience.Group(groupCircle, "Hiking", listOf(sam))
    private val hikingBoth get() = hiking.copy(members = listOf(merry, sam))
    private val pippin = OdinId("pippin.test")

    private suspend fun Call.addedTo(): Pair<String, List<String>> = decrypted(this, filesyncSecret).jsonObject.let { body ->
        body["circleId"]!!.jsonPrimitive.content to body["odinIds"]!!.jsonArray.map { it.jsonPrimitive.content }
    }

    private suspend fun Call.revoked(): Pair<String, String> = decrypted(this, filesyncSecret).jsonObject.let { body ->
        body["circleId"]!!.jsonPrimitive.content to body["odinId"]!!.jsonPrimitive.content
    }

    private fun outcome(odinId: String, kind: String, errorCode: String? = null) =
        """{"odinId":"$odinId","kind":"$kind"${errorCode?.let { ""","errorCode":"$it"""" }.orEmpty()}}"""

    private suspend fun additions() = calls.filter { it.path.endsWith("/add-many") }.map { it.addedTo() }

    private suspend fun revocations() = calls.filter { it.path.endsWith("/revoke") }.map { it.revoked() }

    @Test
    fun addingToAGroupLetsTheNewMemberInAndNamesThemForTelling() = runTest {
        unsealed = listOf("merry.test")

        assertEquals(FilesyncJoined(listOf(merry), emptyMap()), sharing.setGroupMembers(hiking, listOf(sam, merry)))

        val added = additions()
        assertEquals(listOf(recipientsCircle.toString() to listOf("merry.test"), groupCircle.toString() to listOf("merry.test")), added)
        val sealed = decrypted(calls.single { it.path.endsWith("/share-key/members") }, filesyncSecret).jsonObject["members"]!!.jsonArray
        assertEquals(listOf("merry.test"), sealed.map { it.jsonObject["odinId"]!!.jsonPrimitive.content })
        assertTrue(calls.none { it.path.endsWith("/revoke") })
        // Whatever the group may edit, the newcomer may through its circle: no shares to read.
        assertTrue(calls.none { it.path.endsWith("/query-batch") })
    }

    @Test
    fun removingFromAGroupRevokesOnlyThem() = runTest {
        sharing.setGroupMembers(hiking.copy(members = listOf(merry, sam)), listOf(merry))

        assertEquals(listOf(groupCircle.toString() to "sam.test"), revocations())
        assertTrue(calls.none { it.path.endsWith("/add-many") || it.path.endsWith("/files") })
    }

    @Test
    fun someoneAddedWithoutFilesyncOrWhoseServerIsDownJoinsAndOnlyTheReadyAreSealedTo() = runTest {
        val gandalf = OdinId("gandalf.test")
        unsealed = listOf("merry.test", "pippin.test", "gandalf.test")
        notReady = setOf("pippin.test")
        downPeers = setOf("gandalf.test")

        assertEquals(
            FilesyncJoined(listOf(merry, pippin, gandalf), mapOf(pippin to SealWait.NoDrive, gandalf to SealWait.Unreachable)),
            sharing.setGroupMembers(hiking, listOf(sam, merry, pippin, gandalf)),
        )

        assertTrue(additions().all { it.second == listOf("merry.test", "pippin.test", "gandalf.test") })
        val sealed = decrypted(calls.single { it.path.endsWith("/share-key/members") }, filesyncSecret).jsonObject["members"]!!.jsonArray
        assertEquals(listOf("merry.test"), sealed.map { it.jsonObject["odinId"]!!.jsonPrimitive.content })
    }

    @Test
    fun someoneTheGroupRefusesIsNamed() = runTest {
        refusedByAddMany = listOf("pippin.test")

        val e = assertFailsWith<FilesyncSharingException.RecipientNotAdded> { sharing.setGroupMembers(hiking, listOf(sam, pippin)) }

        assertEquals(listOf(pippin), e.recipients)
    }

    @Test
    fun aSecondShareReusesTheCirclesKey() = runTest {
        sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null)
        sharing.share(listOf(file), toSam, FilesyncAccess.Edit, expiresAt = null)

        assertEquals(1, calls.count { it.path.endsWith("/share-key") && it.request.method == HttpMethod.Put })
    }

    @Test
    fun aShareDoesntNameSomeoneSealedToBeforeAsWaiting() = runTest {
        unsealed = emptyList()
        downPeers = setOf("sam.test")

        assertEquals(FilesyncShared(samsCircle, waiting = emptyMap()), sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null))
    }

    @Test
    fun anEditShareLetsSamWriteThroughTheEditorsCircleAndAViewShareDoesnt() = runTest {
        ceiling = true
        sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null)
        assertTrue(additions().none { it.first == editorsCircle.toString() })

        sharing.share(listOf(file), toSam, FilesyncAccess.Edit, expiresAt = null)

        assertEquals(setOf("sam.test"), editors)
        assertEquals(editorsCircle.toString() to listOf("sam.test"), additions().last())
        val created = calls.filter { it.path.endsWith("/circles/create") }.map { decrypted(it, filesyncSecret).jsonObject }
            .single { it["slug"]!!.jsonPrimitive.content == FilesyncProtocol.EditorsCircleSlug }
        val granted = created["driveGrants"]!!.jsonArray.single().jsonObject["permissionedDrive"]!!.jsonObject["permission"]!!
        assertEquals(setOf(DrivePermission.Write), Json.decodeFromJsonElement(DrivePermissionsSerializer, granted).values.toSet())
        assertTrue(created["grantOn"].let { it == null || it.jsonPrimitive.content == "none" })
    }

    @Test
    fun aFailedEditShareTakesBackTheWriteItGave() = runTest {
        ceiling = true
        rowsRefused = true

        assertFails { sharing.share(listOf(file), toSam, FilesyncAccess.Edit, expiresAt = null) }

        assertEquals(listOf(editorsCircle.toString() to "sam.test"), revocations())
        assertEquals(emptySet(), editors)
    }

    @Test
    fun aSyncOfTheEditorsDuringAnEditShareWaitsForItsRows() = runTest {
        ceiling = true
        rowsLand = CompletableDeferred()

        val shared = async { sharing.share(listOf(file), toSam, FilesyncAccess.Edit, expiresAt = null) }
        rowsArrived.await()
        circlesRead = CompletableDeferred()
        val synced = async { sharing.syncEditors() }
        // Room for a sync that skipped the lock to read the circles before the rows land; a locked one never does.
        assertNull(withContext(Dispatchers.Default) { withTimeoutOrNull(500) { circlesRead.await() } })
        rowsLand.complete(Unit)
        shared.await()
        synced.await()

        assertEquals(setOf("sam.test"), editors)
        assertTrue(calls.none { it.path.endsWith("/revoke") })
    }

    @Test
    fun aCancelledEditShareTakesBackTheWriteItGave() = runTest {
        ceiling = true
        rowsLand = CompletableDeferred()

        val shared = async { sharing.share(listOf(file), toSam, FilesyncAccess.Edit, expiresAt = null) }
        rowsArrived.await()
        assertEquals(setOf("sam.test"), editors)
        shared.cancelAndJoin()

        assertEquals(emptySet(), editors)
    }

    @Test
    fun someoneTheirCirclesSkipIsNamedAndNothingIsShared() = runTest {
        refusedByAddMany = listOf("sam.test")

        val e = assertFailsWith<FilesyncSharingException.RecipientNotAdded> { sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null) }

        assertEquals(listOf(sam), e.recipients)
        assertFalse(e.reviewFirst)
        assertTrue(calls.none { it.path.endsWith("/shares") })
    }

    @Test
    fun aSecondEditShareWithSomeoneAlreadyAnEditorShares() = runTest {
        ceiling = true
        sharing.share(listOf(file), toSam, FilesyncAccess.Edit, expiresAt = null)

        sharing.share(listOf(file), toSam, FilesyncAccess.Edit, expiresAt = null)

        assertEquals(setOf("sam.test"), editors)
        assertEquals(2, calls.count { it.path.endsWith("/shares") && it.request.method != HttpMethod.Get })
    }

    @Test
    fun someoneAlreadyInTheirCircleIsNoRefusal() = runTest {
        alreadyMembers = listOf("sam.test")

        sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null)

        assertTrue(calls.any { it.path.endsWith("/shares") })
    }

    @Test
    fun aGroupShareGoesToTheGroupThoughTheirCircleRefusesOne() = runTest {
        refusedByAddMany = listOf("merry.test")

        sharing.share(listOf(file), FilesyncAudience.Group(groupCircle, "Hiking", listOf(merry, sam)), FilesyncAccess.View, expiresAt = null)

        assertTrue(calls.any { it.path.endsWith("/shares") })
    }

    @Test
    fun aSkipWithNoErrorCodeIsNoRefusal() {
        val outcome = Json.decodeFromString<EnrollmentOutcome>("""{"odinId":"sam.test","kind":"skipped","errorCode":"noErrorCode"}""")
        assertFalse(outcome.refused)
    }

    @Test
    fun someoneNotReviewedYetIsToldToBeReviewedFirst() = runTest {
        refusedByAddMany = listOf("sam.test")
        refusedBecause = "contactNotReviewed"

        val e = assertFailsWith<FilesyncSharingException.RecipientNotAdded> { sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null) }

        assertEquals(listOf(sam), e.recipients)
        assertTrue(e.reviewFirst)
        assertTrue(calls.none { it.path.endsWith("/shares") })
    }

    @Test
    fun someoneTheEditorsCircleRefusesIsNamedAndNothingIsShared() = runTest {
        ceiling = true
        refusedByAddMany = listOf("sam.test")

        val e = assertFailsWith<FilesyncSharingException.RecipientNotAdded> { sharing.share(listOf(file), toSam, FilesyncAccess.Edit, expiresAt = null) }

        assertEquals(listOf(sam), e.recipients)
        assertTrue(calls.none { it.path.endsWith("/shares") })
    }

    private fun JsonObject.granted(): Set<DrivePermission> =
        this["driveGrants"]!!.jsonArray
            .map { it.jsonObject["permissionedDrive"]!!.jsonObject }
            .filter { it["drive"]!!.jsonObject["alias"]!!.jsonPrimitive.content == FilesyncProtocol.DriveAlias.toString() }
            .flatMapTo(mutableSetOf()) { Json.decodeFromJsonElement(DrivePermissionsSerializer, it["permission"]!!).values }

    private suspend fun updates() = calls.filter { it.path.endsWith("/definitions/update") }.map { decrypted(it, filesyncSecret).jsonObject }

    private suspend fun groupGrants(id: Uuid = groupCircle) = updates().filter { it["id"]!!.jsonPrimitive.content == id.toString() }.map { it.granted() }

    private val viewGrant = setOf(DrivePermission.Read, DrivePermission.React, DrivePermission.Comment)

    private fun editorsAre(vararg members: String) {
        editors = members.toSet()
        fun grant(writes: Boolean) =
            """[{"permissionedDrive":{"drive":{"alias":"${FilesyncProtocol.DriveAlias}","type":"${filesyncLabeledDrive.drive.type}"},"permission":"read,react,comment${if (writes) ",write" else ""}"}}]"""
        val other = otherGroupWrites?.let { """{"circle":{"id":"$otherGroup","name":"Climbing","slug":"gfedcba9876543","appId":"$appId","driveGrants":${grant(it)}},"members":["pippin.test"]},""" }.orEmpty()
        circles = """[
            {"circle":{"id":"$samsCircle","name":"sam.test","designation":"individual","appId":"$appId"},"members":["sam.test"]},
            {"circle":{"id":"$groupCircle","name":"$groupName","slug":"g0123456789abc","disabled":$groupDisabled,"appId":"$appId","driveGrants":${grant(groupWrites)}},"members":["merry.test","sam.test"]},
            $other
            {"circle":{"id":"$editorsCircle","name":"Filesync editors","slug":"${FilesyncProtocol.EditorsCircleSlug}","appId":"$appId"},"members":[${members.joinToString { "\"$it\"" }}]}
        ]"""
    }

    @Test
    fun anEditShareWithAGroupGivesItsCircleWriteBeforeItsRowsAndMakesNoOneAnEditor() = runTest {
        ceiling = true
        editorsAre()

        // The fake refuses the group's Write row unless its circle grants Write by then.
        sharing.share(listOf(file), hikingBoth, FilesyncAccess.Edit, expiresAt = null)

        assertEquals(listOf(viewGrant + DrivePermission.Write), groupGrants())
        assertTrue(additions().none { it.first == editorsCircle.toString() })
    }

    @Test
    fun aFailedEditShareWithAGroupTakesBackTheWriteItGave() = runTest {
        ceiling = true
        editorsAre()
        rowsRefused = true

        assertFails { sharing.share(listOf(file), hikingBoth, FilesyncAccess.Edit, expiresAt = null) }

        assertEquals(listOf(viewGrant + DrivePermission.Write, viewGrant), groupGrants())
    }

    @Test
    fun aViewShareReplacingAGroupsEditTakesItsCirclesWriteOnceTheRowsAreDown() = runTest {
        ceiling = true
        groupWrites = true
        editorsAre()
        sharedPages += """{"searchResults":[${sharedFile("map.png", groupCircle, "read")}],"hasMoreRows":false}"""

        sharing.share(listOf(file), hikingBoth, FilesyncAccess.View, expiresAt = null)

        assertEquals(listOf(viewGrant), groupGrants())
        // A member's computer that still read the rows at Edit sends its next file with them: refused once Write is gone.
        assertTrue(calls.indexOfFirst { it.path.endsWith("/shares") } < calls.indexOfFirst { it.path.endsWith("/definitions/update") })
    }

    @Test
    fun upkeepTakesWriteFromAGroupWhoseEditShareEndedAndLeavesOneThatStillHasIt() = runTest {
        groupWrites = true
        editorsAre()
        sharedPages += """{"searchResults":[${sharedFile("map.png", groupCircle, "read")}],"hasMoreRows":false}"""
        sharing.syncEditors()
        assertEquals(listOf(viewGrant), groupGrants())

        calls.clear()
        groupWrites = true
        editorsAre()
        sharedPages += """{"searchResults":[${sharedFile("map.png", groupCircle, "readWrite")}],"hasMoreRows":false}"""
        sharing.syncEditors()
        assertEquals(emptyList(), groupGrants())
    }

    @Test
    fun aDisabledGroupKeepsWriteWhileItsRowsAskItAndIsNotSharedWithForEdit() = runTest {
        ceiling = true
        groupWrites = true
        groupDisabled = true
        editorsAre()

        // Its rows still ask Write: enabled again, it works at once.
        sharedPages += """{"searchResults":[${sharedFile("map.png", groupCircle, "readWrite")}],"hasMoreRows":false}"""
        sharing.syncEditors()
        assertEquals(emptyList(), groupGrants())

        sharedPages += """{"searchResults":[${sharedFile("map.png", groupCircle, "read")}],"hasMoreRows":false}"""
        sharing.syncEditors()
        assertEquals(listOf(viewGrant), groupGrants())

        calls.clear()
        val e = assertFailsWith<FilesyncSharingException.GroupGone> { sharing.share(listOf(file), hikingBoth, FilesyncAccess.Edit, expiresAt = null) }
        assertEquals(groupCircle, e.circleId)
        assertEquals(emptyList(), groupGrants())
    }

    @Test
    fun oneGroupsRefusedUpdateLeavesTheNextOneCorrected() = runTest {
        groupWrites = true
        otherGroupWrites = true
        editorsAre()
        updatesRefusedFor = setOf(groupCircle)

        assertFails { sharing.syncEditors() }

        assertEquals(listOf(viewGrant), groupGrants(otherGroup))
    }

    @Test
    fun aRefusedEditorRemovalStillTakesTheGroupsWrite() = runTest {
        groupWrites = true
        editorsAre("merry.test", "sam.test")
        revokesRefused = true

        assertFails { sharing.syncEditors() }

        assertEquals(listOf(viewGrant), groupGrants())
    }

    @Test
    fun theCircleIsRewrittenAsItIsNowNotAsItWasBeforeTheScan() = runTest {
        groupWrites = true
        editorsAre()
        // Renamed in the owner console while the shares were being read.
        afterCirclesRead = {
            groupName = "Trekking"
            editorsAre()
        }

        sharing.syncEditors()

        assertEquals(listOf("Trekking"), updates().map { it["name"]!!.jsonPrimitive.content })
    }

    @Test
    fun membersAnEarlierVersionMadeEditorsForAGroupLeaveTheEditorsAndTheGroupKeepsItsWrite() = runTest {
        groupWrites = true
        editorsAre("merry.test", "sam.test")
        sharedPages += """{"searchResults":[${sharedFile("map.png", groupCircle, "readWrite")}],"hasMoreRows":false}"""

        sharing.syncEditors()

        assertEquals(setOf("merry.test", "sam.test"), revocations().map { it.second }.toSet())
        assertEquals(emptyList(), groupGrants())
    }

    @Test
    fun aViewShareLeavesTheGroupItsWriteWhileAnotherOfItsSharesIsStillEdit() = runTest {
        ceiling = true
        groupWrites = true
        editorsAre()
        // The Edit row is on the second page: the check reads on until every group with Write is accounted for.
        sharedPages += """{"searchResults":[${sharedFile("plan.pdf", groupCircle, "read")}],"cursorState":"next","hasMoreRows":true}"""
        sharedPages += """{"searchResults":[${sharedFile("map.png", groupCircle, "readWrite")}],"hasMoreRows":false}"""

        sharing.share(listOf(file), hikingBoth, FilesyncAccess.View, expiresAt = null)

        assertEquals(emptyList(), groupGrants())
    }

    @Test
    fun anEditShareOfNothingGivesNoOneWrite() = runTest {
        ceiling = true
        editorsAre()

        sharing.share(emptyList(), hikingBoth, FilesyncAccess.Edit, expiresAt = null)

        assertEquals(emptySet(), editors)
        assertEquals(emptyList(), groupGrants())
    }

    @Test
    fun aViewShareThatFailsStillTakesTheWriteItsRowsNoLongerAsk() = runTest {
        ceiling = true
        groupWrites = true
        editorsAre()
        rowsRefused = true

        assertFails { sharing.share(listOf(file), hikingBoth, FilesyncAccess.View, expiresAt = null) }

        assertEquals(listOf(viewGrant), groupGrants())
    }

    @Test
    fun renewingAGroupsEditShareAfterItEndedGivesTheWriteBackFirst() = runTest {
        ceiling = true
        editorsAre()

        sharing.renew(file, hikingBoth, FilesyncAccess.Edit, expiresAt = null)

        assertEquals(listOf(viewGrant + DrivePermission.Write), groupGrants())
        assertEquals(emptySet(), editors)
    }

    @Test
    fun renewingOnePersonsShareIsOneRowAndNothingElse() = runTest {
        ceiling = true
        editorsAre("sam.test")

        sharing.renew(file, toSam, FilesyncAccess.Edit, expiresAt = null)

        assertTrue(calls.none { it.path.endsWith("/add-many") || it.path.endsWith("/circles/create") || it.path.endsWith("/definitions/update") })
        assertEquals(1, calls.count { it.path.endsWith("/shares") })
    }

    @Test
    fun theEditorsAreThePeopleALiveEditShareReachesOnTheirOwn() = runTest {
        editorsAre("pippin.test")
        sharedPages += """{"searchResults":[${sharedFile("plan.pdf", samsCircle, "readWrite")}],"cursorState":"next","hasMoreRows":true}"""
        sharedPages += """{"searchResults":[${sharedFile("map.png", groupCircle, "readWrite")}],"hasMoreRows":false}"""

        sharing.syncEditors()

        val asked = decrypted(calls.first { it.path.endsWith("/query-batch") }, filesyncSecret).jsonObject["queryParams"]!!.jsonObject
        assertEquals(setOf(samsCircle.toString(), groupCircle.toString()), asked["sharedWith"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
        // Sam has his own Edit share; Merry, only the group's.
        assertEquals(listOf(editorsCircle.toString() to listOf("sam.test")), additions())
        assertEquals(listOf(editorsCircle.toString() to "pippin.test"), revocations())
        // A group found with an Edit row and no Write (another device took it) gets it back.
        assertEquals(listOf(viewGrant + DrivePermission.Write), groupGrants())
    }

    @Test
    fun withNoEditSharesLeftTheEditorsCircleEmptiesAndNoneIsMadeWhenThereWasNone() = runTest {
        editorsAre("sam.test")
        sharedPages += """{"searchResults":[${sharedFile("plan.pdf", samsCircle, "read")}],"hasMoreRows":false}"""
        sharing.syncEditors()
        assertEquals(listOf("sam.test"), revocations().map { it.second })

        calls.clear()
        editorsAre()
        sharedPages += """{"searchResults":[${sharedFile("plan.pdf", samsCircle, "read")}],"hasMoreRows":false}"""
        sharing.syncEditors()
        assertTrue(calls.none { it.path.endsWith("/circles/create") || it.path.endsWith("/add-many") || it.path.endsWith("/revoke") })
    }

    @Test
    fun aViewShareWithNoEditorsReadsNoMore() = runTest {
        sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null)

        assertTrue(calls.none { it.path.endsWith("/query-batch") })
    }

    @Test
    fun anEditorStillJoiningIsNeitherAddedAgainNorLeftIn() = runTest {
        circles = """[
            {"circle":{"id":"$samsCircle","name":"sam.test","designation":"individual","appId":"$appId"},"members":["sam.test"]},
            {"circle":{"id":"$editorsCircle","name":"Filesync editors","slug":"${FilesyncProtocol.EditorsCircleSlug}","appId":"$appId"},"members":[],"pendingMembers":[{"odinId":"sam.test"}]}
        ]"""
        sharedPages += """{"searchResults":[${sharedFile("plan.pdf", samsCircle, "readWrite")}],"hasMoreRows":false}"""
        sharing.syncEditors()
        assertTrue(calls.none { it.path.endsWith("/add-many") || it.path.endsWith("/revoke") })

        sharedPages += """{"searchResults":[${sharedFile("plan.pdf", samsCircle, "read")}],"hasMoreRows":false}"""
        sharing.syncEditors()
        assertEquals(listOf("sam.test"), revocations().map { it.second })
    }

    @Test
    fun aShareCarriesItsExpiry() = runTest {
        sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = 1_900_000_000_000)

        val share = decrypted(calls.single { it.path.endsWith("/shares") }, filesyncSecret).jsonObject["shares"]!!.jsonArray.single().jsonObject
        assertEquals("1900000000000", share["expiresAt"]!!.jsonPrimitive.content)
    }

    @Test
    fun someoneWithoutAFilesyncDriveIsSharedWithAndWaitsForTheKey() = runTest {
        samHasFilesync = false

        assertEquals(FilesyncShared(samsCircle, waiting = mapOf(sam to SealWait.NoDrive)), sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null))
        assertEquals(1, calls.count { it.path.endsWith("/shares") })
        assertTrue(calls.none { it.path.endsWith("/share-key/members") })
    }

    @Test
    fun comingOnlineSealsToWhoeverIsReadyThenWaitsBeforeAskingAgain() = runTest {
        val upkeep = FilesyncShareUpkeep(sharing, MutableStateFlow(true), EventBus(), backgroundScope)
        sharedPages += """{"searchResults":[],"hasMoreRows":false}"""

        upkeep.upkeep()
        assertEquals(listOf("sam.test"), decrypted(calls.single { it.path.endsWith("/share-key/members") }, filesyncSecret).jsonObject["members"]!!.jsonArray.map { it.jsonObject["odinId"]!!.jsonPrimitive.content })
        assertEquals(1, calls.count { it.path.endsWith("/circles/with-members") }, "both parts on one read of the circles")

        calls.clear()
        upkeep.upkeep()
        assertTrue(calls.isEmpty(), "a phone back in the foreground a minute later asks nothing")
    }

    @Test
    fun aDriveWhoseKeyOthersHoldIsSharedWithButNotSealedToUntilItIsPrivate() = runTest {
        collaborative = true

        assertEquals(FilesyncShared(samsCircle, waiting = mapOf(sam to SealWait.NotPrivate)), sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null))
        assertEquals(1, calls.count { it.path.endsWith("/shares") })
        assertTrue(calls.none { it.path.endsWith("/share-key/members") })
    }

    @Test
    fun oneUnreachableServerLeavesOnlyItsPersonWaitingForTheKey() = runTest {
        circles = """[{"circle":{"id":"$groupCircle","name":"Hiking","slug":"g0123456789abc","appId":"$appId"},"members":["merry.test","sam.test"]}]"""
        unsealed = listOf("merry.test", "sam.test")
        downPeers = setOf("merry.test")

        sharing.upkeep { _, part -> part() }

        val sealed = decrypted(calls.single { it.path.endsWith("/share-key/members") }, filesyncSecret).jsonObject["members"]!!.jsonArray
        assertEquals(listOf("sam.test"), sealed.map { it.jsonObject["odinId"]!!.jsonPrimitive.content })
    }

    @Test
    fun aRefusalOfTheAppsOwnTokenLeavesFilesyncSignedIn() = runTest {
        assertEquals(false, sharing.signOutIfRefused(UnauthorizedException()))
        assertTrue(filesyncSession.signedIn)

        filesyncRefused = true
        assertEquals(true, sharing.signOutIfRefused(UnauthorizedException()))
        assertEquals(false, filesyncSession.signedIn)
    }

    @Test
    fun aRefusalOrAnUnreachableServerSharesAndLeavesThePersonWaitingForTheKey() = runTest {
        samGrantsWrite = false
        assertEquals(FilesyncShared(samsCircle, waiting = mapOf(sam to SealWait.Unreachable)), sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null))
        samGrantsWrite = true
        samUnreachable = true
        assertEquals(FilesyncShared(samsCircle, waiting = mapOf(sam to SealWait.Unreachable)), sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null))
        assertEquals(2, calls.count { it.path.endsWith("/shares") })
        assertTrue(calls.none { it.path.endsWith("/share-key/members") })
    }

    @Test
    fun onceSamHasADriveTheKeyIsSealedToHimNextTime() = runTest {
        samHasFilesync = false
        sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null)
        assertTrue(calls.none { it.path.endsWith("/share-key/members") })

        samHasFilesync = true
        sharing.upkeep { _, part -> part() }

        val sealed = decrypted(calls.single { it.path.endsWith("/share-key/members") }, filesyncSecret).jsonObject
        assertEquals(listOf("sam.test"), sealed["members"]!!.jsonArray.map { it.jsonObject["odinId"]!!.jsonPrimitive.content })
    }

    @Test
    fun theFilesSharedWithSamComeFromTheFilterPageByPageWithTheAccessTheirShareGives() = runTest {
        sharedPages += """{"searchResults":[${sharedFile("plan.pdf", samsCircle, "readWrite")}],"cursorState":"next","hasMoreRows":true}"""
        sharedPages += """{"searchResults":[${sharedFile("notes.txt", samsCircle, "read")}, ${sharedFile("other.txt", recipientsCircle, "read")}],"hasMoreRows":false}"""

        val shared = sharing.sharedWithAudience(toSam)

        assertEquals(listOf("plan.pdf" to FilesyncAccess.Edit, "notes.txt" to FilesyncAccess.View), shared.map { it.node.name to it.access })
        val queries = calls.filter { it.path.endsWith("/query-batch") }
        assertTrue(queries.all { it.asFilesync })
        val asked = queries.map { decrypted(it, filesyncSecret).jsonObject }
        assertTrue(asked.all { q -> q["queryParams"]!!.jsonObject["sharedWith"]!!.jsonArray.map { it.jsonPrimitive.content } == listOf(samsCircle.toString()) })
        assertTrue(asked.all { it["resultOptionsRequest"]!!.jsonObject["includeShares"]!!.jsonPrimitive.content.toBoolean() })
        assertEquals("next", asked[1]["resultOptionsRequest"]!!.jsonObject["cursorState"]!!.jsonPrimitive.content)
        // Shared folders are listed too, and nothing in Recently deleted or deleted for good.
        val params = asked.first()["queryParams"]!!.jsonObject
        assertEquals(listOf("active"), params["fileState"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(setOf(FilesyncProtocol.FolderFileType, FilesyncProtocol.FileFileType), params["fileType"]!!.jsonArray.map { it.jsonPrimitive.int }.toSet())
        assertEquals(FilesyncStatus.Live.archivalStatus.toSet(), params["archivalStatus"]!!.jsonArray.map { it.jsonPrimitive.int }.toSet())
    }

    private fun marker(
        names: String,
        sender: OdinId?,
        sync: Boolean? = null,
        fileId: Uuid = Uuid.random(),
        versionTag: Uuid? = null,
        key: KeyHeader = KeyHeader.newRandom16(),
        uniqueId: Uuid = Uuid.random(),
        extra: String = "",
    ): String {
        markerFileIds += fileId
        val syncField = sync?.let { ""","sync":$it""" }.orEmpty() + extra
        return OdinSystemSerializer.serialize(
            ServerFile(
                fileId = fileId,
                driveId = FilesyncProtocol.DriveAlias,
                fileState = FileState.Active,
                fileSystemType = FileSystemType.Standard,
                sharedSecretEncryptedKeyHeader = runBlocking { EncryptedKeyHeader.encryptKeyHeaderAes(key, ByteArray(16) { 9 }, SecureByteArray(filesyncSecret)) },
                fileMetadata = FileMetadata(
                    isEncrypted = true,
                    senderOdinId = sender,
                    versionTag = versionTag,
                    appData = AppFileMetaData(
                        uniqueId = uniqueId,
                        fileType = FilesyncProtocol.MarkerFileType,
                        content = Base64.encode(runBlocking { key.encryptDataAes("""{"odinId":"$names","driveAlias":"${FilesyncProtocol.DriveAlias}"$syncField}""".encodeToByteArray()) }),
                    ),
                ),
                serverMetadata = ServerMetadata(),
            )
        )
    }

    @Test
    fun theSharersAreTheMarkersKeptHereAndOnesLeftByOthersOnlyWhenTheyNameTheirSender() = runTest {
        sharedPages += """{"searchResults":[${marker("merry.test", frodo)}, ${marker("sam.test", sam)}, ${marker("pippin.test", sam)}, ${marker("gandalf.test", null)}],"hasMoreRows":false}"""

        assertEquals(listOf(merry, sam, OdinId("gandalf.test")), sharing.sharers().map { it.odinId })
    }

    @Test
    fun theMarkerTheDesktopReadsSaysWhetherToSyncAndAnOlderOneMeansNo() {
        val marker = FilesyncMarker("sam.test", FilesyncProtocol.DriveAlias, sync = true)
        assertEquals("""{"odinId":"sam.test","driveAlias":"${FilesyncProtocol.DriveAlias}","sync":true}""", OdinSystemSerializer.serialize(marker))
        assertEquals(false, OdinSystemSerializer.deserialize<FilesyncMarker>("""{"odinId":"sam.test","driveAlias":"${FilesyncProtocol.DriveAlias}"}""").sync)
    }

    @Test
    fun onlyAMarkerOfOurOwnTurnsSyncOnAndOneASharerLeftNever() = runTest {
        sharedPages += """{"searchResults":[${marker("merry.test", frodo, sync = true)}, ${marker("sam.test", sam, sync = true)}, ${marker("pippin.test", null, sync = true)}],"hasMoreRows":false}"""

        assertEquals(
            listOf(FilesyncSharer(merry, sync = true), FilesyncSharer(sam, sync = false), FilesyncSharer(OdinId("pippin.test"), sync = true)),
            sharing.sharers(),
        )
    }

    @Test
    fun syncingASharerChangesOurMarkerInPlaceAtTheVersionReadKeepingWhatItHolds() = runTest {
        val fileId = Uuid.random()
        val versionTag = Uuid.random()
        val key = KeyHeader.newRandom16()
        val id = FilesyncSharing.markerId(sam, frodo)
        sharedPages += """{"searchResults":[${marker("sam.test", frodo, fileId = fileId, versionTag = versionTag, key = key, uniqueId = id, extra = ""","folder":"Sam"""")}],"hasMoreRows":false}"""

        sharing.setSync(sam, true)

        val asked = decrypted(calls.single { it.path.endsWith("/query-batch") }, filesyncSecret).jsonObject["queryParams"]!!.jsonObject
        assertEquals(listOf(id.toString()), asked["clientUniqueIdAtLeastOne"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertTrue(calls.none { it.path.endsWith("/files") || it.path.endsWith("soft-delete-batch") })
        val update = calls.single { it.request.method == HttpMethod.Patch }
        assertEquals("/api/v2/drives/${FilesyncProtocol.DriveAlias}/files/$fileId", update.path)
        val (metadata, content) = sentMarker(update, key)
        assertEquals(versionTag.toString(), metadata["versionTag"]!!.jsonPrimitive.content)
        assertEquals(false, metadata["allowDistribution"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(true, metadata["isEncrypted"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(SecurityGroupType.Owner.value, metadata["accessControlList"]!!.jsonObject["requiredSecurityGroup"]!!.jsonPrimitive.content)
        val appData = metadata["appData"]!!.jsonObject
        assertEquals(id.toString(), appData["uniqueId"]!!.jsonPrimitive.content)
        assertEquals(FilesyncProtocol.MarkerFileType, appData["fileType"]!!.jsonPrimitive.int)
        assertEquals(0, appData["dataType"]!!.jsonPrimitive.int)
        assertEquals(Json.parseToJsonElement("""{"odinId":"sam.test","driveAlias":"${FilesyncProtocol.DriveAlias}","folder":"Sam","sync":true}"""), content)
    }

    @Test
    fun withNoMarkerYetSyncingWritesOursAlreadyOn() = runTest {
        sharing.setSync(sam, true)

        val added = calls.single { it.path.endsWith("/files") }
        val (metadata, content) = sentMarker(added)
        assertEquals(FilesyncSharing.markerId(sam, frodo).toString(), metadata["appData"]!!.jsonObject["uniqueId"]!!.jsonPrimitive.content)
        assertEquals(true, content.jsonObject["sync"]!!.jsonPrimitive.content.toBoolean())
    }

    @Test
    fun aMarkerSamLeftWhereOursGoesIsReplacedToTurnSyncOnAndLeftAloneToTurnItOff() = runTest {
        val foreign = Uuid.random()
        val foreignVersion = Uuid.random()
        val id = FilesyncSharing.markerId(sam, frodo)
        sharedPages += """{"searchResults":[${marker("sam.test", sam, fileId = foreign, versionTag = foreignVersion, uniqueId = id)}],"hasMoreRows":false}"""
        sharing.setSync(sam, false)
        assertTrue(calls.none { it.request.method == HttpMethod.Patch || it.path.endsWith("soft-delete-batch") || it.path.endsWith("/files") })

        calls.clear()
        sharedPages += """{"searchResults":[${marker("sam.test", sam, fileId = foreign, versionTag = foreignVersion, uniqueId = id)}],"hasMoreRows":false}"""
        sharing.setSync(sam, true)

        val deleted = decrypted(calls.single { it.path.endsWith("soft-delete-batch") }, filesyncSecret).jsonObject["files"]!!.jsonArray.single().jsonObject
        assertEquals(foreign.toString(), deleted["fileId"]!!.jsonPrimitive.content)
        assertEquals(foreignVersion.toString(), deleted["versionTag"]!!.jsonPrimitive.content)
        assertTrue(calls.none { it.request.method == HttpMethod.Patch }, "an update would keep Sam as its sender")
        val (_, content) = sentMarker(calls.single { it.path.endsWith("/files") })
        assertEquals(true, content.jsonObject["sync"]!!.jsonPrimitive.content.toBoolean())
    }

    @Test
    fun aMarkerAnotherDeviceChangedMeanwhileIsReadAgainAndChanged() = runTest {
        val key = KeyHeader.newRandom16()
        val fresh = Uuid.random()
        sharedPages += """{"searchResults":[${marker("sam.test", frodo, versionTag = Uuid.random(), key = key)}],"hasMoreRows":false}"""
        sharedPages += """{"searchResults":[${marker("sam.test", frodo, versionTag = fresh, key = key)}],"hasMoreRows":false}"""
        markerConflicts.set(1)

        sharing.setSync(sam, true)

        val updates = calls.filter { it.request.method == HttpMethod.Patch }
        assertEquals(2, updates.size)
        assertEquals(fresh.toString(), sentMarker(updates.last(), key).first["versionTag"]!!.jsonPrimitive.content)
    }

    @Test
    fun aMarkerThatKeepsChangingElsewhereGivesUpAfterAFewTries() = runTest {
        repeat(3) { sharedPages += """{"searchResults":[${marker("sam.test", frodo, versionTag = Uuid.random())}],"hasMoreRows":false}""" }
        markerConflicts.set(3)

        assertFailsWith<IllegalStateException> { sharing.setSync(sam, true) }
        assertEquals(3, calls.count { it.request.method == HttpMethod.Patch })
    }

    @Test
    fun turningSyncOffKeepsTheMarkerAndOneAlreadyAsAskedIsLeftAlone() = runTest {
        val key = KeyHeader.newRandom16()
        sharedPages += """{"searchResults":[${marker("sam.test", frodo, sync = true, versionTag = Uuid.random(), key = key)}],"hasMoreRows":false}"""
        sharing.setSync(sam, false)
        val off = calls.single { it.request.method == HttpMethod.Patch }
        assertEquals(false, sentMarker(off, key).second.jsonObject["sync"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(calls.none { it.request.method == HttpMethod.Delete || it.path.endsWith("soft-delete-batch") }, "the marker keeps Sam in Shared with me")

        calls.clear()
        sharedPages += """{"searchResults":[${marker("sam.test", frodo, sync = false, versionTag = Uuid.random(), key = key)}],"hasMoreRows":false}"""
        sharing.setSync(sam, false)
        assertTrue(calls.none { it.request.method == HttpMethod.Patch })
    }

    @Test
    fun keepingASharerAgainLeavesTheirSyncAsItIs() = runTest {
        sharedPages += """{"searchResults":[${marker("sam.test", frodo, sync = true)}],"hasMoreRows":false}"""
        sharing.keepSharer(sam)
        assertTrue(calls.none { it.path.endsWith("/files") || it.request.method == HttpMethod.Patch })
    }

    // The fileMetadata a marker write sent and its content, opened with the key it was sent under ([key]: the marker's own).
    private suspend fun sentMarker(write: Call, key: KeyHeader? = null): Pair<JsonObject, JsonElement> {
        val descriptor = uploadDescriptor(write.body, write.request, filesyncSecret)
        val sentKey = OdinSystemSerializer.json.decodeFromJsonElement(EncryptedKeyHeader.serializer(), descriptor["encryptedKeyHeader"]!!)
            .decryptAesToKeyHeader(SecureByteArray(filesyncSecret))
        if (key != null) assertTrue(sentKey.aesKey.toByteArray().contentEquals(key.aesKey.toByteArray()), "the marker keeps its key")
        val metadata = descriptor["fileMetadata"]!!.jsonObject
        val content = sentKey.decrypt(Base64.decode(metadata["appData"]!!.jsonObject["content"]!!.jsonPrimitive.content)).decodeToString()
        return metadata to Json.parseToJsonElement(content)
    }

    @Test
    fun openingAShareKeepsItsSharerOnThisDriveOnce() = runTest {
        sharedPages += """{"searchResults":[],"hasMoreRows":false}"""
        sharing.keepSharer(sam)

        val kept = calls.single { it.path.endsWith("/files") }
        assertEquals("/api/v2/drives/${FilesyncProtocol.DriveAlias}/files", kept.path)
        assertTrue(kept.asFilesync, "on Drive's own sign-in")
        val descriptor = uploadDescriptor(kept.body, kept.request, filesyncSecret)
        val appData = descriptor["fileMetadata"]!!.jsonObject["appData"]!!.jsonObject
        assertEquals(FilesyncSharing.markerId(sam, frodo).toString(), appData["uniqueId"]!!.jsonPrimitive.content)
        assertEquals(FilesyncProtocol.MarkerFileType, appData["fileType"]!!.jsonPrimitive.int)

        calls.clear()
        sharedPages += """{"searchResults":[${marker("sam.test", frodo)}],"hasMoreRows":false}"""
        sharing.keepSharer(sam)
        assertTrue(calls.none { it.path.endsWith("/files") })
    }

    // A file of Frodo's shared with us through [circleId], its key locked with the circle's.
    private fun fromFrodo(circleId: Uuid) = """
        {
          "fileId": "${Uuid.random()}", "driveId": "${FilesyncProtocol.DriveAlias}", "fileState": "active", "fileSystemType": "standard",
          "sharedSecretEncryptedKeyHeader": { "encryptionVersion": 1, "type": "share", "iv": "${Base64.encode(ByteArray(16))}", "encryptedAesKey": "AAAA" },
          "fileMetadata": { "isEncrypted": true, "versionTag": "${Uuid.random()}", "appData": { "uniqueId": "${Uuid.random()}", "fileType": ${FilesyncProtocol.FileFileType}, "content": "AAAA" } },
          "serverMetadata": {},
          "shares": [{ "circleId": "$circleId", "permissions": "read", "created": 1, "modified": 1 }]
        }
    """

    @Test
    fun filesFromAnOwnerWhoHasntReviewedUsSaySoInsteadOfLookingEmpty() = runTest {
        frodoReviewedUs = false
        sharedPages += """{"searchResults":[${fromFrodo(samsCircle)}],"hasMoreRows":false}"""

        val e = assertFailsWith<FilesyncSharingException.NotReviewedByOwner> { sharing.sharedBy(frodo) }
        assertEquals(frodo, e.owner)
    }

    @Test
    fun filesWhoseKeyTheOwnerHasntSealedHereYetSaySo() = runTest {
        sharedPages += """{"searchResults":[${fromFrodo(samsCircle)}],"hasMoreRows":false}"""

        assertEquals(false, assertFailsWith<FilesyncSharingException.NotSealedYet> { sharing.sharedBy(frodo) }.untilPrivate)
        ownDrivePrivate = false
        sharedPages += """{"searchResults":[${fromFrodo(samsCircle)}],"hasMoreRows":false}"""
        assertEquals(true, assertFailsWith<FilesyncSharingException.NotSealedYet> { sharing.sharedBy(frodo) }.untilPrivate, "until this Drive is private")
    }

    @Test
    fun aFileAddedToAFolderSharedWithUsIsLockedForEachOfOurCirclesOnItBoundToTheGlobalTransitIdWePicked() = runTest {
        writeOnlyKey = samsPrivateKey
        val circleKeys = mapOf(samsCircle to ShareKeys.newCircleKey(), groupCircle to ShareKeys.newCircleKey())
        circleKeys.forEach { (circle, key) -> sealedForUs[circle] = ShareKeys.sealCircleKey(key, ShareKeys.pointOfJwk(samsJwk), circle, frodo) }
        val folder = FilesyncHandle(
            Uuid.random(), null, FilesyncProtocol.FolderFileType, KeyHeader.newRandom16(), JsonObject(emptyMap()), null,
            globalTransitId = Uuid.random(),
            shares = listOf(
                ShareRow(samsCircle, DrivePermissionSet(listOf(DrivePermission.Read, DrivePermission.Write)), expiresAt = 99),
                ShareRow(groupCircle, DrivePermissionSet(listOf(DrivePermission.Read))),
                ShareRow(Uuid.random(), DrivePermissionSet(emptyList())),
            ),
        )
        val fileKey = KeyHeader.newRandom16()
        val gtid = Uuid.random()

        val shares = sharing.sharesOfNewFileIn(sam, folder, fileKey, gtid)

        assertEquals(listOf(samsCircle, groupCircle), shares.map { it.circleId }, "a withdrawn row gets nothing")
        assertEquals(listOf(3, 1), shares.map { it.permissions }, "as the folder is shared with each")
        assertEquals(listOf(99L, null), shares.map { it.expiresAt })
        assertTrue(shares.all { it.fileId == Uuid.NIL })
        shares.forEach { share ->
            val opened = ShareKeys.openFileKey(circleKeys.getValue(share.circleId), share.lockedFileKey!!, FilesyncProtocol.DriveAlias, Uuid.random(), gtid, share.circleId)
            assertContentEquals(fileKey.aesKey.toByteArray(), opened)
        }
    }

    @Test
    fun loggingOutForgetsTheCircleKeys() = runTest {
        val events = EventBus()
        FilesyncShareUpkeep(sharing, MutableStateFlow(false), events, backgroundScope)
        sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null)

        // The sign-out's own step signs Filesync out; its end forgets the keys that sign-in unlocked.
        filesyncSession.show(null)
        events.emit(BackendEvent.SessionEnded)
        advanceUntilIdle()
        signIn()
        sharing.share(listOf(file), toSam, FilesyncAccess.View, expiresAt = null)

        assertEquals(2, calls.count { "/connections/circles/" in it.path && it.path.endsWith("/share-key") && it.request.method == HttpMethod.Get })
    }

    @Test
    fun whoeverSharedLastIsAskedForFirst() = runTest {
        sharedPages += """{"searchResults":[],"hasMoreRows":false}"""

        sharing.sharers()

        val options = decrypted(calls.single { it.path.endsWith("/query-batch") }, filesyncSecret).jsonObject["resultOptionsRequest"]!!.jsonObject
        assertEquals("newestFirst", options["ordering"]!!.jsonPrimitive.content)
        assertEquals("createdDate", options["sorting"]!!.jsonPrimitive.content)
    }

    @Test
    fun aNodeMadeInASharedFolderIsSharedLikeIt() = runTest {
        val folder = Uuid.random()
        val node = Uuid.random()
        val newFileId = Uuid.random()
        val circleKey = ShareKeys.newCircleKey()
        storedShareKey = Base64.encode(ShareKeys.lockCircleKey(filesyncAppKey, circleKey, samsCircle))
        sharedPages += """{"searchResults":[${sharedFile("Photos", samsCircle, "readWrite", uniqueId = folder, expiresAt = 1_900_000_000_000)}, ${sharedFile("new.jpg", null, "", uniqueId = node, fileId = newFileId)}],"hasMoreRows":false}"""
        val key = KeyHeader.newRandom16()

        sharing.inherit(folder, node, key)

        val asked = decrypted(calls.single { it.path.endsWith("/query-batch") }, filesyncSecret).jsonObject
        assertEquals(setOf(folder.toString(), node.toString()), asked["queryParams"]!!.jsonObject["clientUniqueIdAtLeastOne"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
        val share = decrypted(calls.single { it.path.endsWith("/shares") }, filesyncSecret).jsonObject["shares"]!!.jsonArray.single().jsonObject
        assertEquals(newFileId.toString(), share["fileId"]!!.jsonPrimitive.content)
        assertEquals(samsCircle.toString(), share["circleId"]!!.jsonPrimitive.content)
        assertEquals(1 + 2 + 4 + 8, share["permissions"]!!.jsonPrimitive.int)
        assertEquals("1900000000000", share["expiresAt"]!!.jsonPrimitive.content)
        val opened = ShareKeys.openFileKey(circleKey, Base64.decode(share["lockedFileKey"]!!.jsonPrimitive.content), FilesyncProtocol.DriveAlias, newFileId, null, samsCircle)
        assertContentEquals(key.aesKey.toByteArray(), opened)
    }

    @Test
    fun aNodeMadeInAnUnsharedFolderStaysPrivate() = runTest {
        val folder = Uuid.random()
        val node = Uuid.random()
        sharedPages += """{"searchResults":[${sharedFile("Photos", null, "", uniqueId = folder)}, ${sharedFile("new.jpg", null, "", uniqueId = node)}],"hasMoreRows":false}"""

        sharing.inherit(folder, node, KeyHeader.newRandom16())
        sharing.inherit(FilesyncProtocol.RootNodeId, node, KeyHeader.newRandom16())

        assertEquals(1, calls.count { it.path.endsWith("/query-batch") }, "the root is never shared")
        assertTrue(calls.none { it.path.endsWith("/shares") })
    }

    private val oldFolder = Uuid.random()
    private val newFolder = Uuid.random()
    private val moved = FilesyncNode(Uuid.random(), oldFolder, false, "emilie.jpg", modifiedMs = null, sizeBytes = 1)
    private val movedFileId = Uuid.random()
    private val movedHandle = FilesyncHandle(movedFileId, null, FilesyncProtocol.FileFileType, KeyHeader.newRandom16(), JsonObject(emptyMap()), null)

    private fun folders(old: Boolean, new: Boolean) =
        """{"searchResults":[${sharedFile("Old", samsCircle.takeIf { old }, "read", uniqueId = oldFolder)}, ${sharedFile("New", samsCircle.takeIf { new }, "read", uniqueId = newFolder, expiresAt = 1_900_000_000_000)}],"hasMoreRows":false}"""

    private fun movedFile(shared: Boolean) =
        """{"searchResults":[${sharedFile("emilie.jpg", samsCircle.takeIf { shared }, "read", uniqueId = moved.nodeId, fileId = movedFileId)}],"hasMoreRows":false}"""

    private suspend fun planMove() = sharing.planMove(listOf(moved), newFolder) { mapOf(it.nodeId to movedHandle) }

    @Test
    fun stoppingSharingAFolderWithSamReachesWhatsInsideItSharedWithHim() = runTest {
        val handle = { FilesyncHandle(Uuid.random(), null, FilesyncProtocol.FileFileType, KeyHeader.newRandom16(), JsonObject(emptyMap()), null) }
        val folder = Uuid.random() to handle()
        val inside = Uuid.random() to handle()
        val othersOnly = Uuid.random() to handle()
        val unshared = Uuid.random() to handle()
        sharedPages += """{"searchResults":[${sharedFile("Photos", samsCircle, "read", uniqueId = folder.first, fileId = folder.second.fileId)}, ${sharedFile("a.jpg", samsCircle, "read", uniqueId = inside.first, fileId = inside.second.fileId)}, ${sharedFile("b.jpg", recipientsCircle, "read", uniqueId = othersOnly.first, fileId = othersOnly.second.fileId)}, ${sharedFile("c.jpg", null, "", uniqueId = unshared.first, fileId = unshared.second.fileId)}],"hasMoreRows":false}"""

        sharing.withdraw(mapOf(folder, inside, othersOnly, unshared), toSam)

        assertEquals(
            setOf("/files/${folder.second.fileId}/shares/$samsCircle", "/files/${inside.second.fileId}/shares/$samsCircle"),
            calls.filter { it.request.method == HttpMethod.Delete }.map { it.path.substringAfter(FilesyncProtocol.DriveAlias.toString()) }.toSet(),
        )
    }

    @Test
    fun stoppingSamsLastEditShareTakesHisWriteAwayThere() = runTest {
        editorsAre("sam.test")
        val handle = FilesyncHandle(Uuid.random(), null, FilesyncProtocol.FileFileType, KeyHeader.newRandom16(), JsonObject(emptyMap()), null)
        val node = Uuid.random()
        sharedPages += """{"searchResults":[${sharedFile("plan.pdf", samsCircle, "readWrite", uniqueId = node, fileId = handle.fileId)}],"hasMoreRows":false}"""

        sharing.withdraw(mapOf(node to handle), toSam)

        assertEquals(listOf(editorsCircle.toString() to "sam.test"), revocations())
    }

    @Test
    fun movingOutOfAFolderSharedWithSamStopsSharingItWithHim() = runTest {
        sharedPages += folders(old = true, new = false)
        sharedPages += movedFile(shared = true)

        val plan = planMove()
        assertEquals(listOf(sam), plan.losingAccess)

        sharing.applyMove(plan, emptyList())
        assertTrue(calls.none { it.request.method == HttpMethod.Delete }, "a node that didn't move keeps its shares")

        sharing.applyMove(plan, listOf(moved.nodeId))
        assertEquals(listOf("/files/$movedFileId/shares/$samsCircle"), calls.filter { it.request.method == HttpMethod.Delete }.map { it.path.substringAfter(FilesyncProtocol.DriveAlias.toString()) })
        assertTrue(calls.none { it.path.endsWith("/shares") })
    }

    @Test
    fun movingIntoAFolderSharedWithSamSharesItLikeTheFolderWithoutAsking() = runTest {
        val circleKey = ShareKeys.newCircleKey()
        storedShareKey = Base64.encode(ShareKeys.lockCircleKey(filesyncAppKey, circleKey, samsCircle))
        sharedPages += folders(old = false, new = true)
        sharedPages += movedFile(shared = false)

        val plan = planMove()
        assertEquals(emptyList(), plan.losingAccess)
        sharing.applyMove(plan, listOf(moved.nodeId))

        val share = decrypted(calls.single { it.path.endsWith("/shares") }, filesyncSecret).jsonObject["shares"]!!.jsonArray.single().jsonObject
        assertEquals(movedFileId.toString(), share["fileId"]!!.jsonPrimitive.content)
        assertEquals("1900000000000", share["expiresAt"]!!.jsonPrimitive.content)
        val opened = ShareKeys.openFileKey(circleKey, Base64.decode(share["lockedFileKey"]!!.jsonPrimitive.content), FilesyncProtocol.DriveAlias, movedFileId, null, samsCircle)
        assertContentEquals(movedHandle.keyHeader.aesKey.toByteArray(), opened)
        assertTrue(calls.none { it.request.method == HttpMethod.Delete })
    }

    @Test
    fun movingBetweenTwoFoldersSharedWithSamChangesNothing() = runTest {
        sharedPages += folders(old = true, new = true)
        sharedPages += movedFile(shared = true)

        val plan = planMove()
        sharing.applyMove(plan, listOf(moved.nodeId))

        assertEquals(emptyList(), plan.losingAccess)
        assertTrue(calls.none { it.path.endsWith("/shares") || it.request.method == HttpMethod.Delete })
    }

    @Test
    fun movingBetweenUnsharedFoldersDoesntWalkWhatsMoved() = runTest {
        sharedPages += folders(old = false, new = false)

        val plan = sharing.planMove(listOf(moved), newFolder) { error("walked") }

        assertEquals(emptyList(), plan.losingAccess)
        assertEquals(1, calls.count { it.path.endsWith("/query-batch") })
    }

    private val appId = FilesyncProtocol.App.id

    @Test
    fun aGroupIsACircleOfTheAppsGrantingWhatRecipientsAreGrantedWithItsMembersInIt() = runTest {
        val group = sharing.createGroup("Hiking", listOf(sam, merry))

        assertEquals(hikingBoth, group)
        val created = decrypted(calls.single { it.path.endsWith("/circles/create") }, filesyncSecret).jsonObject
        assertEquals("Hiking", created["name"]!!.jsonPrimitive.content)
        assertTrue(Regex("g[0-9a-f]{13}").matches(created["slug"]!!.jsonPrimitive.content))
        val declared = filesyncAppRegistration.circles.single { it.slug == FilesyncProtocol.CircleSlug }.drives.single().permissions
        val granted = created["driveGrants"]!!.jsonArray.single().jsonObject["permissionedDrive"]!!.jsonObject["permission"]!!
        assertEquals(declared.toSet(), Json.decodeFromJsonElement(DrivePermissionsSerializer, granted).values.toSet())
        assertTrue(DrivePermission.Write !in declared, "Write would let every member add files anywhere on the drive")
        assertTrue(created["grantOn"].let { it == null || it.jsonPrimitive.content == "none" })
        val added = decrypted(calls.single { it.path.endsWith("/add-many") }, filesyncSecret).jsonObject
        assertEquals(groupCircle.toString(), added["circleId"]!!.jsonPrimitive.content)
        assertEquals(setOf("sam.test", "merry.test"), added["odinIds"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet())
    }

    @Test
    fun aGroupIsMadeEvenWithMembersWhoHaventSetUpFilesync() = runTest {
        samHasFilesync = false

        assertEquals(listOf(merry, sam), sharing.createGroup("Hiking", listOf(sam, merry)).members)
    }

    @Test
    fun aMemberWhoJoinsAtTheirNextCallKeepsTheGroup() = runTest {
        depositedByAddMany = listOf("merry.test")

        val group = sharing.createGroup("Hiking", listOf(sam, merry))

        assertEquals(listOf(merry, sam), group.members)
        assertTrue(calls.none { "/connections/circles/delete" in it.path })
    }

    @Test
    fun aGroupSomeoneCouldntJoinIsDeletedAgain() = runTest {
        refusedByAddMany = listOf("merry.test")

        val e = assertFailsWith<FilesyncSharingException.RecipientNotAdded> { sharing.createGroup("Hiking", listOf(sam, merry)) }

        assertEquals(listOf(merry), e.recipients)
        assertEquals(1, calls.count { "/connections/circles/delete" in it.path })
    }

    @Test
    fun sharingWithAGroupWritesOneRowForItsCircleAndSealsItsKeyToEveryMember() = runTest {
        unsealed = listOf("sam.test", "merry.test")

        // Hiking is among the app's circles, with its grants: giving it Write would show.
        editorsAre()
        sharing.share(listOf(file), hikingBoth, FilesyncAccess.View, expiresAt = null)

        assertEquals(emptyList(), groupGrants(), "a group with only View shares isn't given Write")
        val share = decrypted(calls.single { it.path.endsWith("/shares") }, filesyncSecret).jsonObject["shares"]!!.jsonArray.single().jsonObject
        assertEquals(groupCircle.toString(), share["circleId"]!!.jsonPrimitive.content)
        val members = decrypted(calls.single { it.path.endsWith("/share-key/members") }, filesyncSecret).jsonObject["members"]!!.jsonArray
        assertEquals(setOf("sam.test", "merry.test"), members.map { it.jsonObject["odinId"]!!.jsonPrimitive.content }.toSet())
        assertTrue(calls.none { decryptedOrNull(it)?.jsonObject?.get("designation")?.jsonPrimitive?.content == "individual" }, "no individual circle for a group")
    }

    @Test
    fun groupsComeFirstByNameThenPeopleAndTheAppsOtherCirclesAreLeftOut() = runTest {
        circles = """[
            {"circle":{"id":"$samsCircle","name":"sam.test","designation":"individual","appId":"$appId"},"members":["sam.test"]},
            {"circle":{"id":"$groupCircle","name":"Hiking","slug":"g0123456789abc","appId":"$appId"},"members":["sam.test","merry.test"]},
            {"circle":{"id":"${Uuid.random()}","name":"Old","slug":"g0123456789abd","disabled":true,"appId":"$appId"},"members":["sam.test"]},
            {"circle":{"id":"$recipientsCircle","name":"Filesync","slug":"${FilesyncProtocol.CircleSlug}","appId":"$appId"},"members":["sam.test"]},
            {"circle":{"id":"${Uuid.random()}","name":"Family","slug":"g0123456789abe"},"members":["sam.test"]}
        ]"""

        assertEquals(listOf(hikingBoth, FilesyncAudience.Person(sam)), sharing.audiences())
    }

    @Test
    fun theMarkerIdIsTheSameOnEveryDeviceAndDiffersByDirection() {
        assertEquals(FilesyncSharing.markerId(frodo, sam), FilesyncSharing.markerId(OdinId("Frodo.Test"), sam))
        assertTrue(FilesyncSharing.markerId(frodo, sam) != FilesyncSharing.markerId(sam, frodo))
        assertEquals(14, FilesyncSharing.individualSlug(sam).length)
    }

    @Test
    fun stoppingSharingWithSamEndsEveryShareOfHisAndKeepsHisCircle() = runTest {
        val plan = Uuid.random()
        val binned = Uuid.random()
        sharedPages += """{"searchResults":[${sharedFile("plan.pdf", samsCircle, "read", fileId = plan)},${sharedFile("old.pdf", samsCircle, "read", fileId = binned)}],"hasMoreRows":false}"""

        sharing.stopSharingWith(toSam)

        assertEquals(
            setOf("/files/$plan/shares/$samsCircle", "/files/$binned/shares/$samsCircle"),
            calls.filter { it.request.method == HttpMethod.Delete }.map { it.path.substringAfter(FilesyncProtocol.DriveAlias.toString()) }.toSet(),
        )
        val query = decrypted(calls.first { it.path.endsWith("/query-batch") }, filesyncSecret).jsonObject
        assertEquals("createdDate", query["resultOptionsRequest"]!!.jsonObject["sorting"]!!.jsonPrimitive.content, "by change date, the server leaves out a share just written")
        val asked = query["queryParams"]!!.jsonObject
        assertEquals(samsCircle.toString(), asked["sharedWith"]!!.jsonArray.single().jsonPrimitive.content)
        assertTrue(asked["archivalStatus"].let { it == null || it is JsonNull }, "what's in Recently deleted stops being shared too")
        assertTrue(calls.none { "/connections/circles/delete" in it.path })
    }

    @Test
    fun sharesWrittenWhileItStopsAreEndedInLaterPasses() = runTest {
        val ids = List(3) { Uuid.random() }
        ids.forEach { sharedPages += """{"searchResults":[${sharedFile("f.pdf", samsCircle, "read", fileId = it)}],"hasMoreRows":false}""" }

        sharing.stopSharingWith(toSam)

        assertEquals(
            ids.map { "/files/$it/shares/$samsCircle" },
            calls.filter { it.request.method == HttpMethod.Delete }.map { it.path.substringAfter(FilesyncProtocol.DriveAlias.toString()) },
            "the third pass's withdrawal counts: the read after it finds nothing",
        )
    }

    @Test
    fun aShareThatCantBeEndedFailsTheStopButTheRestEndsAndSoDoesItsWrite() = runTest {
        ceiling = true
        editorsAre("sam.test")
        val edited = Uuid.random()
        val stuck = Uuid.random()
        val stuckRow = sharedFile("stuck.pdf", samsCircle, "read", fileId = stuck)
        // The stuck share first, the Edit share past the few ended at a time with it.
        val between = List(7) { sharedFile("f.pdf", samsCircle, "read") }
        sharedPages += """{"searchResults":[${(listOf(stuckRow) + between + sharedFile("plan.pdf", samsCircle, "readWrite", fileId = edited)).joinToString(",")}],"hasMoreRows":false}"""
        // Every later read, the editors' check's too, finds only the stuck share.
        repeat(4) { sharedPages += """{"searchResults":[$stuckRow],"hasMoreRows":false}""" }
        withdrawsRefusedFor = setOf(stuck)

        assertFailsWith<ClientException> { sharing.stopSharingWith(toSam) }

        assertTrue(calls.any { it.request.method == HttpMethod.Delete && "/files/$edited/" in it.path }, "the share after the stuck one was still ended")
        assertEquals(emptySet(), editors, "his Edit share is gone, so he isn't an editor")
    }

    @Test
    fun aStopNoneOfWhoseFirstFewGoThroughEndsThereAndLeavesTheRowsAfterUntried() = runTest {
        val ids = List(9) { Uuid.random() }
        sharedPages += """{"searchResults":[${ids.joinToString(",") { sharedFile("f.pdf", samsCircle, "read", fileId = it) }}],"hasMoreRows":false}"""
        withdrawsTheServerFailsOn = ids.take(8).toSet()

        assertFailsWith<ServerException> { sharing.stopSharingWith(toSam) }

        val tried = calls.filter { it.request.method == HttpMethod.Delete }
        assertEquals(4, tried.count { "/files/${ids.first()}/" in it.path }, "tried and retried")
        assertTrue(tried.none { "/files/${ids.last()}/" in it.path }, "the next few at a time would each wait as long to fail")
    }

    @Test
    fun aShareRefusedBecauseItsFileWentMeanwhileDoesNotFailTheStop() = runTest {
        val gone = Uuid.random()
        sharedPages += """{"searchResults":[${sharedFile("gone.pdf", samsCircle, "read", fileId = gone)}],"hasMoreRows":false}"""
        withdrawsRefusedFor = setOf(gone)

        sharing.stopSharingWith(toSam)

        assertEquals(1, calls.count { it.request.method == HttpMethod.Delete }, "the read after it found nothing left")
    }

    @Test
    fun sharesThatKeepBeingWrittenFailTheStopAfterItsLastPass() = runTest {
        repeat(4) { sharedPages += """{"searchResults":[${sharedFile("f.pdf", samsCircle, "read")}],"hasMoreRows":false}""" }

        assertFailsWith<IllegalStateException> { sharing.stopSharingWith(toSam) }

        assertEquals(3, calls.count { it.request.method == HttpMethod.Delete })
    }

    @Test
    fun aReadOfWhatIsSharedThatFailsOnceIsAskedAgain() = runTest {
        sharedPages += """{"searchResults":[${sharedFile("f.pdf", samsCircle, "read")}],"hasMoreRows":false}"""
        pageReadFailures.set(1)

        sharing.stopSharingWith(toSam)

        assertEquals(1, calls.count { it.request.method == HttpMethod.Delete })
    }

    @Test
    fun stoppingWithSomeoneWhoseCircleIsNotFoundFailsAndDoesNotSayItStopped() = runTest {
        assertFailsWith<IllegalStateException> { sharing.stopSharingWith(FilesyncAudience.Person(OdinId("nobody.test"))) }
        assertTrue(calls.none { it.request.method == HttpMethod.Delete })
    }

    @Test
    fun oneFailedAnswerDoesNotHideEveryoneSharedWithNow() = runTest {
        sharesAnythingFailures.set(1)
        assertEquals(listOf<FilesyncAudience>(toSam), sharing.sharedWithNow())
    }

    @Test
    fun someoneWhoseAnswerNeverComesStaysListed() = runTest {
        nothingSharedWith = setOf(samsCircle)
        sharesAnythingFailures.set(4)
        assertEquals(listOf<FilesyncAudience>(toSam), sharing.sharedWithNow())
    }

    @Test
    fun aRefusedSignInIsNotTakenForSomeoneSharedWith() = runTest {
        sharesAnythingFailsWith = io.ktor.http.HttpStatusCode.Unauthorized
        sharesAnythingFailures.set(1)
        assertFailsWith<UnauthorizedException> { sharing.sharedWithNow() }
    }

    @Test
    fun someoneNothingIsSharedWithIsNotAmongThoseSharedWithNowButCanStillBePicked() = runTest {
        nothingSharedWith = setOf(samsCircle)
        assertEquals(emptyList(), sharing.sharedWithNow())
        assertEquals(listOf<FilesyncAudience>(toSam), sharing.audiences(), "the share sheet lists them as before")

        nothingSharedWith = emptySet()
        assertEquals(listOf<FilesyncAudience>(toSam), sharing.sharedWithNow())
        val query = calls.last { it.path.endsWith("/query-batch") }.let { decrypted(it, filesyncSecret) }.jsonObject
        assertEquals("createdDate", query["resultOptionsRequest"]!!.jsonObject["sorting"]!!.jsonPrimitive.content)
        val asked = query["queryParams"]!!.jsonObject
        assertTrue(asked["archivalStatus"].let { it == null || it is JsonNull }, "a share on something in Recently deleted counts: restored, it's shared again")
    }

    // The screen's side of it, over the same server.
    @Volatile private var shown = FilesyncSharingState()
    private val events = Channel<FilesyncUiEvent>(Channel.UNLIMITED)

    private fun TestScope.controller() = FilesyncSharingController(
        backgroundScope, sharing,
        object : FilesyncSharingSteps {
            override suspend fun restore() = true
            override suspend fun signInUrl(onDone: suspend (Boolean) -> Unit) = error("nothing here signs in")
            override suspend fun permission(): FilesyncSharingPermission? = null
        },
        handles = { emptyMap() },
        listFolders = { FilesyncNodes(emptyMap(), emptyMap()) },
        tell = { _, _ -> emptyList() },
        writeScope = backgroundScope,
        state = { shown },
        update = { change -> shown = change(shown) },
        send = events::send,
    )

    // In real time: the server answers on its own threads.
    private suspend fun nextEvent() = withContext(Dispatchers.Default) { withTimeout(5_000) { events.receive() } }
    private suspend fun until(what: String, reached: () -> Boolean) =
        withContext(Dispatchers.Default) { assertTrue(withTimeoutOrNull(5_000) { while (!reached()) delay(10) } != null, what) }

    private fun sharedWithSam(name: String, node: Uuid = Uuid.random(), file: Uuid = Uuid.random()) =
        """{"searchResults":[${sharedFile(name, samsCircle, "read", uniqueId = node, fileId = file)}],"hasMoreRows":false}"""

    @Test
    fun stopSharingFromTheirViewIsBusyBeforeItRunsThenClosesTheViewAndSaysSo() = runTest {
        shown = FilesyncSharingState(on = true, recipient = toSam, recipientFiles = emptyList(), sharedWithNow = listOf(toSam))
        sharedPages += sharedWithSam("plan.pdf")
        nothingSharedWith = setOf(samsCircle)
        val controller = controller()

        controller.stopSharingAll()
        assertEquals(toSam.id, shown.stoppingAll, "before any of it has run")
        controller.stopSharingAll()

        assertEquals<FilesyncUiEvent>(FilesyncUiEvent.StoppedSharing(toSam), nextEvent())
        assertNull(shown.recipient, "their view is closed")
        until("it's no longer busy and they're no longer listed") { shown.stoppingAll == null && shown.sharedWithNow.isEmpty() }
        assertEquals(1, calls.count { it.request.method == HttpMethod.Delete }, "the second press started nothing")
        assertNull(events.tryReceive().getOrNull())
    }

    @Test
    fun aStopThatFailsSaysSoAndShowsWhatIsStillShared() = runTest {
        shown = FilesyncSharingState(on = true, recipient = toSam, recipientFiles = emptyList())
        val stuck = Uuid.random()
        // Every read, the view's after it too, finds the share that can't be ended.
        repeat(8) { sharedPages += sharedWithSam("stuck.pdf", file = stuck) }
        withdrawsRefusedFor = setOf(stuck)

        controller().stopSharingAll()

        assertEquals(FilesyncError.StopAllFailed, (nextEvent() as FilesyncUiEvent.Error).error)
        assertEquals(toSam, shown.recipient, "the view stays")
        until("the view lists what's left") { shown.stoppingAll == null && shown.recipientFiles?.map { it.node.name } == listOf("stuck.pdf") }
    }

    @Test
    fun aShareWithThoseBeingStoppedStartsNothingAndOneWithSomeoneElseDoes() = runTest {
        val asked = FilesyncSharingState(on = true, shareWith = listOf(moved), stoppingAll = toSam.id)
        shown = asked
        val controller = controller()

        controller.share(toSam, FilesyncAccess.View, FilesyncExpiry.Never, "")
        assertEquals(asked, shown)

        controller.share(hikingBoth, FilesyncAccess.View, FilesyncExpiry.Never, "")
        assertTrue(shown.sending)
    }

    @Test
    fun stoppingOneFileTakesItOutOfTheListItWasStoppedIn() = runTest {
        val node = Uuid.random()
        val file = Uuid.random()
        repeat(2) { sharedPages += sharedWithSam("plan.pdf", node, file) }
        shown = FilesyncSharingState(on = true)
        val controller = controller()
        controller.openRecipient(toSam)
        until("their files are listed") { shown.recipientFiles?.size == 1 }

        controller.stopSharing(node)

        until("it left the list") { shown.recipientFiles?.isEmpty() == true }
        assertEquals(1, calls.count { it.request.method == HttpMethod.Delete })
    }

    @Test
    fun stoppingOneFileWithAnotherViewOpenedMeanwhileLeavesThatViewsListAndReadsWhoIsSharedWith() = runTest {
        val node = Uuid.random()
        val file = Uuid.random()
        repeat(2) { sharedPages += sharedWithSam("plan.pdf", node, file) }
        shown = FilesyncSharingState(on = true, sharedWithNow = listOf(toSam))
        nothingSharedWith = setOf(samsCircle, groupCircle)
        val controller = controller()
        controller.openRecipient(toSam)
        until("their files are listed") { shown.recipientFiles?.size == 1 }

        controller.stopSharing(node)
        // The group's view, opened before the answer; the same file is shared with it.
        shown = shown.copy(recipient = hikingBoth)

        until("who is shared with was read again") { shown.sharedWithNow.isEmpty() }
        assertEquals(listOf(node), shown.recipientFiles?.map { it.node.nodeId }, "the group's list isn't the one it was stopped in")
    }

    private companion object {
        const val NO_FILES = """{"searchResults":[],"hasMoreRows":false}"""
    }

    private suspend fun decrypted(call: Call, secret: ByteArray): JsonElement =
        Json.parseToJsonElement(CryptoHelper.decryptContentAsString(call.body.decodeToString(), secret))

    private suspend fun decryptedOrNull(call: Call): JsonElement? =
        runCatching { decrypted(call, if (call.asFilesync) filesyncSecret else appSecret) }.getOrNull()
}
