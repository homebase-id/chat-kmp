package id.homebase.core.location

import id.homebase.api.client.contacts.ContactKeys
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.core.feed.newInMemoryJdbcDriver
import id.homebase.core.config.LOCATION_APP
import id.homebase.api.youauth.AppNotSignedIn
import id.homebase.api.youauth.AppSession
import id.homebase.api.client.CryptoHelper
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.drives.FileDecryptionException
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.ServerFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.crypto.ShareKeys
import id.homebase.api.crypto.ZkLock
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.AppClients
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.DrivePermissionSet
import id.homebase.api.client.drives.shares.ShareRow
import id.homebase.core.config.EMERGENCY_LOCATION_CIRCLE_ID
import id.homebase.core.config.locationLabeledDrive
import id.homebase.core.ui.screens.filesync.MemoryStore
import id.homebase.core.ui.screens.filesync.NoFiles
import id.homebase.core.ui.screens.location.model.LOCATION_DEVICE_FILE_TYPE
import id.homebase.core.ui.screens.location.model.LOCATION_TRACK_FILE_TYPE
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.uuid.Uuid

// The Location app shares its files with its Emergency circle on its own token, and an emergency contact opens them
// with the circle key sealed to their own Location drive.
class LocationEmergencySharesTest {
    private val frodo = OdinId("frodo.test")
    private val sam = OdinId("sam.test")
    private val drive = locationLabeledDrive.drive
    private val circle = Uuid.parseHex(EMERGENCY_LOCATION_CIRCLE_ID)
    private val chatSecret = ByteArray(16) { 1 }
    private val locationSecret = ByteArray(16) { 2 }
    private val locationAppKey = ByteArray(16) { 3 }
    private val driveKey = ByteArray(16) { 4 }
    private val now = 1_800_000_000_000L

    // A Location drive's write-only key: the pair odin-core's ClientLockedKeyHeaderVectorTests uses
    private val jwk =
        """{"kty":"EC","crv":"P-384","x":"yjx33dKI7M4I3IUdOl1Tdqf4mqLGyXnYEBg_Oo3B9_QjOxI1ol2usFU1t3FhnQ18","y":"FkGMeDRw4PJSFlCwESYb59Nltf3qE7Q5IXaUK2OiplW8aWP3oTWZQ5YZYdzJ7ReN"}"""
    private val privateKey = Base64.decode(
        "MIG2AgEAMBAGByqGSM49AgEGBSuBBAAiBIGeMIGbAgEBBDCZAel29rv0BgBwa7LGp4+tmSi5g4LlRzkW9/ZLQNgeVdrB44imUOGeaKmn1eiPZsShZANiAATKPHfd0ojszgjchR06XVN2p/iaosbJedgQGD86jcH39CM7EjWiXa6wVTW3cWGdDXwWQYx4NHDg8lIWULARJhvn02W1/eoTtDkhdpQrY6KmVbxpY/ehNZlDlhlh3MntF40="
    )

    private class Call(val request: HttpRequestData, val body: ByteArray) {
        val asLocation get() = request.headers[HttpHeaders.Authorization] == "Bearer location-token"
        val path get() = request.url.encodedPath
    }

    private val calls = CopyOnWriteArrayList<Call>()
    private val keyStore = MemoryStore()

    // What the server holds and answers.
    private var zeroKnowledge = true
    private var hasCopy = true
    private var circleGrant = "read"
    private var storedShareKey: String? = null
    private var unsealed = listOf<String>()
    private val memberDrives = mutableMapOf<String, String>()
    private var hours = emptyList<String>()
    private var devices = emptyList<String>()
    private var sealedForUs: ByteArray? = null
    private var circleListed = true
    private var circleUpdateRefused = false
    private var grantDown = false
    private var ownersShareKeyRoute = true
    private var ownersServerDown = false
    private var landed: String? = null
    private var sealRefused = false
    private var refusedHere = emptySet<String>()
    private var unanswered = emptyMap<String, String>()

    private val engine = MockEngine { request ->
        val call = Call(request, request.body.toByteArray()).also { calls += it }
        val path = call.path
        val body = when {
            path.endsWith("/auth/context") ->
                if (grantDown) return@MockEngine respond("""{"title":"down"}""", HttpStatusCode.ServiceUnavailable, json) else grant()
            path.endsWith("/connections/circles/with-members") && !circleListed -> "[]"
            path.endsWith("/connections/circles/definitions/update") && circleUpdateRefused ->
                return@MockEngine respond("""{"title":"refused","errorCode":"argumentError"}""", HttpStatusCode.Forbidden, json)
            "/peer/" in path && path.endsWith("/share-key") && ownersServerDown ->
                return@MockEngine respond("""{"title":"down"}""", HttpStatusCode.ServiceUnavailable, json)
            "/peer/" in path && path.endsWith("/share-key") && !ownersShareKeyRoute ->
                return@MockEngine respond("""{"title":"Not found"}""", HttpStatusCode.NotFound, json)
            path.endsWith("/connections/circles/with-members") ->
                """[{"circle":{"id":"$circle","name":"Emergency Location Access","driveGrants":[{"permissionedDrive":{"drive":{"alias":"${drive.alias}","type":"${drive.type}"},"permission":"$circleGrant"}}]},"members":["sam.test"]}]"""
            path.endsWith("/connections/circles/definitions/update") -> "{}"
            path.endsWith("/share-key/unsealed-members") -> unsealed.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }
            path.endsWith("/share-key/members") ->
                if (sealRefused) return@MockEngine respond("""{"title":"bad point","errorCode":"argumentError"}""", HttpStatusCode.BadRequest, json) else "{}"
            "/peer/" in path && path.endsWith("/share-key") -> """{"sealedKey":${sealedForUs?.let { "\"${Base64.encode(it)}\"" } ?: "null"}}"""
            path.endsWith("/share-key") && request.method == HttpMethod.Get -> """{"appKeyLockedShareKey":${storedShareKey?.let { "\"$it\"" } ?: "null"}}"""
            path.endsWith("/share-key") -> "{}".also { storedShareKey = decrypted(call).jsonObject["appKeyLockedShareKey"]!!.jsonPrimitive.content }
            "/contacts/" in path && path.endsWith("/keys") -> return@MockEngine respond("""{"title":"Not found"}""", HttpStatusCode.NotFound, json)
            path.endsWith("/apps/location/drives/location/public-key") -> {
                val member = path.substringAfter("/peer/").substringBefore("/")
                if (member in refusedHere) return@MockEngine respond("""{"title":"Forbidden"}""", HttpStatusCode.Forbidden, json)
                unanswered[member]?.let { return@MockEngine respond(it, HttpStatusCode.BadRequest, json) }
                memberDrives[member] ?: return@MockEngine respond("""{"title":"no drive there","errorCode":"invalidDrive"}""", HttpStatusCode.BadRequest, json)
            }
            "/by-uid/" in path && request.method == HttpMethod.Get -> landed ?: return@MockEngine respond("""{"title":"Not found"}""", HttpStatusCode.NotFound, json)
            path.endsWith("/files/query-batch") -> {
                val types = decrypted(call).jsonObject["queryParams"]!!.jsonObject["fileType"]!!.jsonArray.map { it.jsonPrimitive.int }
                val files = if (LOCATION_TRACK_FILE_TYPE in types) hours else devices
                """{"searchResults":[${files.joinToString()}],"hasMoreRows":false}"""
            }
            path.endsWith("/drives/${drive.alias}/shares") -> "{}"
            path.endsWith("/connections/circles/add") || path.endsWith("/connections/circles/revoke") -> "{}"
            else -> error("unexpected ${request.method} $path")
        }
        respond(body, headers = json)
    }

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun contactKeys() = ContactKeys(http, chat, DatabaseManager({ newInMemoryJdbcDriver() }))
    private val chat = CredentialsManager()
    private val http = HttpClient(engine)
    private val location = AppSession(LOCATION_APP)
    private val apps = AppClients(mapOf("location" to AppClient(location, http, NoFiles, DriveFileProviderCached(http, chat, NoFiles))))
    private val shares = LocationEmergencyShares(apps, ConnectionNetworkProvider(http, chat), CoroutineScope(SupervisorJob()), contactKeys(), store = keyStore, now = { now })

    private fun grant(): String {
        val copy = if (zeroKnowledge && hasCopy) runBlocking {
            """,
              "zkAppKeyEncryptedStorageKey": "${Base64.encode(ZkLock.lock(driveKey, locationAppKey))}",
              "zkStorageKeyEncryptedWriteOnlyPrivateKey": "${Base64.encode(ZkLock.lock(privateKey, driveKey))}""""
        } else ""
        return """{"caller":{"odinId":"frodo.test","securityLevel":"app"},"permissionContext":{"permissionGroups":[{"driveGrants":[{
            "permissionedDrive":{"drive":{"alias":"${drive.alias}","type":"${drive.type}"},"permission":"readWrite"},
            "isZeroKnowledge": $zeroKnowledge$copy}]}]}}"""
    }

    private fun signIn(identity: OdinId = frodo) = runBlocking {
        chat.setActiveCredentials(ApiCredentials.create(identity, "chat-token", SecureByteArray(chatSecret)))
        location.show(AppSignIns(identity, mapOf("location" to AppSignIn("location-token", Base64.encode(locationSecret), Base64.encode(locationAppKey)))))
    }

    @AfterTest
    fun signOut() = runBlocking { location.show(null) }

    private suspend fun decrypted(call: Call): JsonElement =
        Json.parseToJsonElement(CryptoHelper.decryptContentAsString(call.body.decodeToString(), if (call.asLocation) locationSecret else chatSecret))

    private fun file(fileType: Int, key: KeyHeader, userDate: Long? = null, sharedWithCircle: Boolean = false, fileId: Uuid = Uuid.random(), uniqueId: Uuid? = null): String {
        val server = ServerFile(
            fileId = fileId,
            driveId = drive.alias,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            sharedSecretEncryptedKeyHeader = runBlocking { EncryptedKeyHeader.encryptKeyHeaderAes(key, ByteArray(16) { 9 }, SecureByteArray(locationSecret)) },
            fileMetadata = FileMetadata(
                isEncrypted = true,
                appData = AppFileMetaData(uniqueId = uniqueId, fileType = fileType, userDate = userDate, content = Base64.encode(runBlocking { key.encryptDataAes("{}".encodeToByteArray()) })),
            ),
            serverMetadata = ServerMetadata(),
        )
        val rows = if (sharedWithCircle) """[{"circleId":"$circle","permissions":"read","created":1,"modified":1}]""" else "[]"
        return OdinSystemSerializer.serialize(server).removeSuffix("}") + ""","shares":$rows}"""
    }

    private suspend fun shareRows(): List<JsonObject> =
        calls.filter { it.path.endsWith("/shares") }.flatMap { decrypted(it).jsonObject["shares"]!!.jsonArray.map(JsonElement::jsonObject) }

    @Test
    fun aNewFileOnThePrivateDriveGoesWithLocationsTokenAndARowItsEmergencyCircleOpens() = runTest {
        signIn()
        val fileKey = KeyHeader.newRandom16()
        shares.upkeep()

        val sharing = shares.forNewFile(Uuid.random(), fileKey)

        assertEquals("location", sharing.app)
        val row = sharing.shares!!.single()
        assertEquals(circle, row.circleId)
        assertEquals(1, row.permissions, "Read only: the circle may write nothing")
        val circleKey = ShareKeys.openCircleKey(locationAppKey, Base64.decode(storedShareKey!!), circle)
        assertContentEquals(
            fileKey.aesKey.toByteArray(),
            ShareKeys.openFileKey(circleKey, row.lockedFileKey!!, drive.alias, Uuid.random(), sharing.globalTransitId, circle),
        )

        // Before the first share, once per sign-in: the older circle's Read becomes the time-boxed read, on Location's token
        shares.upkeep()
        shares.forNewFile(Uuid.random(), KeyHeader.newRandom16())
        val update = calls.single { it.path.endsWith("/definitions/update") }
        assertTrue(update.asLocation)
        val grants = decrypted(update).jsonObject["driveGrants"]!!.jsonArray
        assertEquals("conditionaltemporalread", grants.single().jsonObject["permissionedDrive"]!!.jsonObject["permission"]!!.jsonPrimitive.content)
        assertTrue(calls.filter { "/share-key" in it.path || "/auth/context" in it.path }.all { it.asLocation })
    }

    @Test
    fun aCircleAlreadyTimeBoxedIsLeftAlone() = runTest {
        signIn()
        circleGrant = "conditionalTemporalRead"

        shares.upkeep()

        assertTrue(calls.none { it.path.endsWith("/definitions/update") })
    }

    @Test
    fun onADriveThatIsntPrivateAFileGoesWithLocationsTokenAndNoRow() = runTest {
        signIn()
        zeroKnowledge = false

        assertEquals(LocationFileSharing(app = "location"), shares.forNewFile(Uuid.random(), KeyHeader.newRandom16()))
        assertTrue(calls.none { "/circles/" in it.path })
    }

    @Test
    fun onAPrivateDriveThisDeviceHasNoKeyForYetAFileWaits() = runTest {
        signIn()
        hasCopy = false

        assertFailsWith<FileDecryptionException.NoDriveKey> { shares.forNewFile(Uuid.random(), KeyHeader.newRandom16()) }
    }

    @Test
    fun anEmergencyContactIsAddedOnlyOnLocationsSignIn_andRemovedOnChatsWithoutIt() = runTest {
        signIn()
        shares.addContact(sam)
        shares.removeContact(sam)
        assertEquals(listOf("/circles/add", "/circles/revoke"), calls.filter { it.asLocation }.map { it.path.substringAfter("/connections") })
        assertTrue(calls.none { !it.asLocation && "/circles/" in it.path })

        location.show(null)
        calls.clear()
        assertFailsWith<AppNotSignedIn> { shares.addContact(sam) }
        assertTrue(calls.isEmpty())
        shares.removeContact(sam)
        assertEquals(listOf("/circles/revoke"), calls.filter { !it.asLocation }.map { it.path.substringAfter("/connections") })
    }

    @Test
    fun withoutTheLocationSignInAFileGoesAsBefore() = runTest {
        chat.setActiveCredentials(ApiCredentials.create(frodo, "chat-token", SecureByteArray(chatSecret)))

        assertEquals(LocationFileSharing(), shares.forNewFile(Uuid.random(), KeyHeader.newRandom16()))
        assertTrue(calls.isEmpty())
    }

    @Test
    fun upkeepSealsOnlyToPrivateLocationDrivesAndSharesTheLastSevenDaysNotSharedYet() = runTest {
        signIn()
        unsealed = listOf("sam.test", "merry.test", "pippin.test")
        memberDrives["sam.test"] = """{"publicKeyJwk":${Json.encodeToString(jwk)},"publicKeyCrc32":0,"isZeroKnowledge":true,"sharingModel":"selectiveShare"}"""
        memberDrives["merry.test"] = """{"publicKeyJwk":${Json.encodeToString(jwk)},"publicKeyCrc32":0,"isZeroKnowledge":false,"sharingModel":"collaborative"}"""
        val recentKey = KeyHeader.newRandom16()
        val recentId = Uuid.random()
        val deviceKey = KeyHeader.newRandom16()
        val deviceId = Uuid.random()
        hours = listOf(
            file(LOCATION_TRACK_FILE_TYPE, recentKey, userDate = now - 2.hours.inWholeMilliseconds, fileId = recentId),
            file(LOCATION_TRACK_FILE_TYPE, KeyHeader.newRandom16(), userDate = now - 3.hours.inWholeMilliseconds, sharedWithCircle = true),
        )
        devices = listOf(file(LOCATION_DEVICE_FILE_TYPE, deviceKey, fileId = deviceId))

        shares.upkeep()

        val circleKey = ShareKeys.openCircleKey(locationAppKey, Base64.decode(storedShareKey!!), circle)
        val sealed = decrypted(calls.single { it.path.endsWith("/share-key/members") }).jsonObject["members"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("sam.test"), sealed.map { it["odinId"]!!.jsonPrimitive.content }, "Merry's drive is the server's, Pippin has none yet")
        assertEquals(listOf(OdinId("merry.test"), OdinId("pippin.test")), shares.waitingContacts.value, "the ones to help update")
        assertContentEquals(circleKey, ShareKeys.unsealCircleKey(Base64.decode(sealed.single()["sealedKey"]!!.jsonPrimitive.content), privateKey, circle, sam))

        val hourQuery = calls.filter { it.path.endsWith("/files/query-batch") }.map { decrypted(it) }.single { (it as? JsonObject)?.get("queryParams")?.jsonObject?.get("fileType")?.jsonArray?.map { t -> t.jsonPrimitive.int } == listOf(LOCATION_TRACK_FILE_TYPE) }
        assertEquals(now - 7.days.inWholeMilliseconds, hourQuery.jsonObject["queryParams"]!!.jsonObject["userDate"]!!.jsonObject["start"]!!.jsonPrimitive.content.toLong())

        val rows = shareRows().associateBy { Uuid.parse(it["fileId"]!!.jsonPrimitive.content) }
        assertEquals(setOf(recentId, deviceId), rows.keys, "the hour already shared isn't shared again")
        assertTrue(calls.filter { it.path.endsWith("/shares") }.all { it.asLocation })
        for ((id, key) in listOf(recentId to recentKey, deviceId to deviceKey)) {
            val locked = Base64.decode(rows.getValue(id)["lockedFileKey"]!!.jsonPrimitive.content)
            assertContentEquals(key.aesKey.toByteArray(), ShareKeys.openFileKey(circleKey, locked, drive.alias, id, null, circle))
        }
    }

    // A refusal may be this app's own missing permission, not their drive: they aren't told to update for it.
    @Test
    fun aContactWhoseKeyIsRefusedHereIsntNamedAsNeedingToUpdate() = runTest {
        signIn()
        unsealed = listOf("sam.test", "merry.test")
        refusedHere = setOf("sam.test")
        memberDrives["merry.test"] = """{"publicKeyJwk":${Json.encodeToString(jwk)},"publicKeyCrc32":0,"isZeroKnowledge":false,"sharingModel":"collaborative"}"""

        shares.upkeep()

        assertEquals(listOf(OdinId("merry.test")), shares.waitingContacts.value)
    }

    // The Location screen asks on first composition and again on resume: one round of peer calls, not two, and
    // what it names once that round is done is what the round found.
    @Test
    fun anUpkeepAskedForWhileOneIsPendingIsntRunTwice() = runTest {
        signIn()
        unsealed = listOf("sam.test")
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val unsealedReads = { calls.count { it.path.endsWith("/share-key/unsealed-members") } }

        val first = shares.upkeepIn(scope)
        assertSame(first, shares.upkeepIn(scope))
        first.join()
        assertEquals(1, unsealedReads())
        assertEquals(listOf(OdinId("sam.test")), shares.waitingContacts.value)

        shares.upkeepIn(scope).join()
        assertEquals(2, unsealedReads(), "once it's done, the next one runs")
    }

    // Our server answers 400 for a contact's server it can't reach, and for an answer it didn't expect: only InvalidDrive is "no drive".
    @Test
    fun aContactWhoseServerDidntAnswerIsntNamedAsNeedingToUpdate() = runTest {
        signIn()
        unsealed = listOf("sam.test", "merry.test", "pippin.test")
        unanswered = mapOf(
            "sam.test" to """{"title":"Failed while calling remote identity (sam.test)"}""",
            "merry.test" to """{"title":"Unhandled peer error response from [merry.test]: BadRequest","errorCode":"unhandledScenario"}""",
        )

        shares.upkeep()

        assertEquals(listOf(OdinId("pippin.test")), shares.waitingContacts.value)
    }

    @Test
    fun aMemberItCantSealToDoesntKeepTheFilesFromBeingShared() = runTest {
        signIn()
        unsealed = listOf("sam.test")
        memberDrives["sam.test"] = """{"publicKeyJwk":${Json.encodeToString(jwk)},"publicKeyCrc32":0,"isZeroKnowledge":true,"sharingModel":"selectiveShare"}"""
        sealRefused = true
        val recentId = Uuid.random()
        hours = listOf(file(LOCATION_TRACK_FILE_TYPE, KeyHeader.newRandom16(), userDate = now - 2.hours.inWholeMilliseconds, fileId = recentId))

        shares.upkeep()

        assertEquals(listOf(recentId), shareRows().map { Uuid.parse(it["fileId"]!!.jsonPrimitive.content) })
    }

    // Right after "Make private" and the sign-in again it asks for: contacts are sealed to and the days shared.
    @Test
    fun aSignInAgainSetsOffTheUpkeep() = runTest {
        signIn()
        hours = listOf(file(LOCATION_TRACK_FILE_TYPE, KeyHeader.newRandom16(), userDate = now - 2.hours.inWholeMilliseconds))
        val signedInAgain = MutableSharedFlow<Unit>()
        LocationEmergencyShares(apps, ConnectionNetworkProvider(http, chat), CoroutineScope(SupervisorJob()), contactKeys(), signedInAgain, store = keyStore, now = { now })

        withContext(Dispatchers.Default) {
            withTimeout(10_000) {
                while (signedInAgain.subscriptionCount.value == 0) delay(10)
                signedInAgain.emit(Unit)
                while (calls.none { it.path.endsWith("/shares") }) delay(10)
            }
        }
        assertEquals(1, shareRows().size)
    }

    @Test
    fun anEmergencyContactOpensASharedFileWithTheKeySealedToTheirOwnLocationDrive() = runTest {
        signIn(identity = sam)
        val circleKey = ShareKeys.newCircleKey()
        sealedForUs = ShareKeys.sealCircleKey(circleKey, ShareKeys.pointOfJwk(jwk), circle, sam)
        val fileKey = KeyHeader.newRandom16()
        val globalTransitId = Uuid.random()
        val locked = ShareKeys.lockFileKeyByGlobalTransitId(circleKey, fileKey.aesKey.toByteArray(), drive.alias, globalTransitId, circle)

        val opened = shares.fileKeysOf(frodo).open(Uuid.random(), globalTransitId, emptyList(), locked)

        assertContentEquals(fileKey.aesKey.toByteArray(), opened!!.toByteArray())
        assertTrue(calls.all { it.asLocation })
    }

    // Grants that can't be read in full might still be plain Read: nothing is shared with such a circle.
    @Test
    fun aCircleWhoseGrantsCantBeReadIsSharedNothing() = runTest {
        signIn()
        circleGrant = "read,someFutureFlag"

        shares.upkeep()
        assertEquals(LocationFileSharing(app = "location"), shares.forNewFile(Uuid.random(), KeyHeader.newRandom16()))
        assertTrue(calls.none { it.path.endsWith("/definitions/update") || it.path.endsWith("/share-key") })
    }

    // The owner's first password login makes the circle, within the same sign-in: the next upkeep finds it, and
    // until then a file doesn't ask for every circle again.
    @Test
    fun aCircleMadeLaterInTheSignInIsSharedWithOnceUpkeepFindsIt() = runTest {
        signIn()
        circleListed = false
        shares.upkeep()
        assertNull(shares.forNewFile(Uuid.random(), KeyHeader.newRandom16()).shares)
        assertNull(shares.forNewFile(Uuid.random(), KeyHeader.newRandom16()).shares)
        assertEquals(1, calls.count { it.path.endsWith("/with-members") }, "a file never asks for the circles itself")

        circleListed = true
        shares.upkeep()
        assertEquals(circle, shares.forNewFile(Uuid.random(), KeyHeader.newRandom16()).shares!!.single().circleId)
    }

    // A refused setup or a server out of reach doesn't hold the points: the file goes without a row, which upkeep adds.
    @Test
    fun aFailedSetupSendsTheFileWithoutItsRow() = runTest {
        signIn()
        circleUpdateRefused = true
        assertFailsWith<Exception> { shares.upkeep() }
        assertEquals(LocationFileSharing(app = "location"), shares.forNewFile(Uuid.random(), KeyHeader.newRandom16()))

        grantDown = true
        assertEquals(LocationFileSharing(app = "location"), LocationEmergencyShares(apps, ConnectionNetworkProvider(http, chat), CoroutineScope(SupervisorJob()), contactKeys(), store = keyStore, now = { now }).forNewFile(Uuid.random(), KeyHeader.newRandom16()))
    }

    @Test
    fun anOwnersCircleKeyIsReadOnlyForASharedFileAndAnOlderServerLeavesItUnopened() = runTest {
        signIn(identity = sam)
        val keys = shares.fileKeysOf(frodo)
        assertTrue(calls.none { "/peer/" in it.path }, "nothing read before a shared file turns up")

        ownersShareKeyRoute = false
        assertNull(keys.open(Uuid.random(), Uuid.random(), emptyList(), ByteArray(45)))
        assertNull(keys.open(Uuid.random(), Uuid.random(), emptyList(), ByteArray(45)))
        assertEquals(1, calls.count { "/peer/" in it.path }, "read once per emergency read")
    }

    // A copy sealed to a drive key this reader no longer has leaves the shared files out, not the whole read.
    // Not reaching the owner isn't "not shared yet": the read fails, and Locate says so.
    @Test
    fun anOwnerOutOfReachFailsTheReadRatherThanCountingAsUnshared() = runTest {
        signIn(identity = sam)
        ownersServerDown = true
        val keys = shares.fileKeysOf(frodo)

        assertFailsWith<Exception> { keys.open(Uuid.random(), Uuid.random(), emptyList(), ByteArray(45)) }
        assertEquals(0, keys.unopened)
    }

    // A file sent without its row while the circle couldn't be set up: upkeep shares it if it has landed, and one
    // still on its way is shared, alone, when its upload completes.
    @Test
    fun aFileSentWithoutItsRowIsSharedByUpkeepOrWhenItLands() = runTest {
        signIn()
        circleUpdateRefused = true
        val landedEarly = Uuid.random()
        val stillOnItsWay = Uuid.random()
        val landedEarlyId = Uuid.random()
        assertNull(shares.forNewFile(landedEarly, KeyHeader.newRandom16()).shares)
        assertNull(shares.forNewFile(stillOnItsWay, KeyHeader.newRandom16()).shares)
        hours = listOf(file(LOCATION_TRACK_FILE_TYPE, KeyHeader.newRandom16(), userDate = now - 1.hours.inWholeMilliseconds, fileId = landedEarlyId, uniqueId = landedEarly))

        // Not tried again per upload while the setup is known to fail.
        shares.fileSent(stillOnItsWay)
        circleUpdateRefused = false
        shares.upkeep()
        assertEquals(listOf(landedEarlyId), shareRows().map { Uuid.parse(it["fileId"]!!.jsonPrimitive.content) })

        val laterId = Uuid.random()
        landed = file(LOCATION_TRACK_FILE_TYPE, KeyHeader.newRandom16(), fileId = laterId, uniqueId = stillOnItsWay)
        shares.fileSent(stillOnItsWay)
        withContext(Dispatchers.Default) { withTimeout(10_000) { while (shareRows().size < 2) delay(10) } }
        assertEquals(laterId, Uuid.parse(shareRows().last()["fileId"]!!.jsonPrimitive.content))
    }

    // An emergency-locate push wakes the phone in a fresh process: its files still get their row, from the key kept
    // when the circle was set up in the foreground, without setting anything up on the way.
    @Test
    fun aProcessWokenInTheBackgroundStillSharesWithTheKeptCircleKey() = runTest {
        signIn()
        shares.upkeep()
        val woken = LocationEmergencyShares(apps, ConnectionNetworkProvider(http, chat), CoroutineScope(SupervisorJob()), contactKeys(), store = keyStore, now = { now })
        calls.clear()

        assertEquals(circle, woken.forNewFile(Uuid.random(), KeyHeader.newRandom16()).shares!!.single().circleId)
        assertTrue(calls.none { it.path.endsWith("/with-members") || "/share-key" in it.path }, "no setup on a wake")

        woken.forgetAll()
        assertNull(LocationEmergencyShares(apps, ConnectionNetworkProvider(http, chat), CoroutineScope(SupervisorJob()), contactKeys(), store = keyStore, now = { now })
            .forNewFile(Uuid.random(), KeyHeader.newRandom16()).shares, "gone with the sign-out")
    }

    @Test
    fun aKeyThatDoesntOpenLeavesTheFileOutNotTheRead() = runTest {
        signIn(identity = sam)
        val otherPoint = ShareKeys.pointOfJwk("""{"kty":"EC","crv":"P-384","x":"${"A".repeat(64)}","y":"${"B".repeat(64)}"}""")
        sealedForUs = runCatching { ShareKeys.sealCircleKey(ShareKeys.newCircleKey(), otherPoint, circle, sam) }.getOrNull() ?: ByteArray(97) { 2 }

        assertNull(shares.fileKeysOf(frodo).open(Uuid.random(), Uuid.random(), emptyList(), ByteArray(45)))
    }

    @Test
    fun aRowForAnotherCircleIsntThisReaders() = runTest {
        signIn(identity = sam)
        val other = ShareRow(Uuid.random(), DrivePermissionSet(listOf(DrivePermission.Read)))

        assertNull(shares.fileKeysOf(frodo).open(Uuid.random(), Uuid.random(), listOf(other), ByteArray(45)))
        assertTrue(calls.none { "/peer/" in it.path })
    }

    // Counted, so Locate can say why it shows nothing rather than an empty history.
    @Test
    fun aFileFromAnOwnerWhoHasntSealedToThisContactYetStaysUnopenedAndIsCounted() = runTest {
        signIn(identity = sam)
        val keys = shares.fileKeysOf(frodo)

        assertNull(keys.open(Uuid.random(), Uuid.random(), emptyList(), ByteArray(45)))
        assertNull(keys.open(Uuid.random(), Uuid.random(), emptyList(), ByteArray(45)))
        assertEquals(2, keys.unopened)
    }
}
