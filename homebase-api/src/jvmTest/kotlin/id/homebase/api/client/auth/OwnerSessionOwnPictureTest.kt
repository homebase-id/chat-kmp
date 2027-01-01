@file:OptIn(ExperimentalUuidApi::class, ExperimentalEncodingApi::class)

package id.homebase.api.client.auth

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.TestTempDirs
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.client.contacts.PublicAvatarRevisions
import id.homebase.api.client.contacts.emptyContactRepository
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.payload.payloadReaderOver
import id.homebase.api.client.profile.FakeFileOperationsProvider
import id.homebase.api.client.profile.OwnProfileReader
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.PublicProfileProviderCached
import id.homebase.api.client.profile.land
import id.homebase.api.client.profile.ownProfileFile
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.sync.buildCredentials
import id.homebase.api.sync.database.DatabaseManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** The picture on the user's own screens comes from the Profile drive's files in the device's database. */
class OwnerSessionOwnPictureTest {

    private val profileDrive = SystemDriveConstants.profileDrive.alias
    private val aesKey = ByteArray(16) { (it + 1).toByte() }
    private val iv = ByteArray(16) { 0x11 }

    private val onlyMe = Uuid.parse("aaaaaaaa-0000-0000-0000-000000000001")
    private val connections = Uuid.parse("bbbbbbbb-0000-0000-0000-000000000002")
    private val limited = Uuid.parse("cccccccc-0000-0000-0000-000000000003")
    private val public = Uuid.parse("dddddddd-0000-0000-0000-000000000004")
    private val bio = Uuid.parse("eeeeeeee-0000-0000-0000-000000000005")

    private val requests = mutableListOf<String>()
    private var offline = false
    private var payloadStatus = HttpStatusCode.OK
    private var publicStatus = HttpStatusCode.OK

    // A stored picture answers with its file's id and version, encrypted unless it is the public one.
    private val http = HttpClient(MockEngine { request ->
        check(!offline) { "no network" }
        val path = request.url.encodedPath
        requests += path
        when {
            path.endsWith("/pub/image") -> respond(if (publicStatus == HttpStatusCode.OK) "from /pub/image ${request.url.host}" else "", publicStatus)
            !path.endsWith("/payload/prfl_key") -> error("unexpected request $path")
            payloadStatus != HttpStatusCode.OK -> respond("", payloadStatus)
            else -> {
                val fileId = listOf(onlyMe, connections, limited, public).single { it.toString() in path }
                val bytes = stored(fileId, request.url.parameters["lastModified"]!!.toLong()).encodeToByteArray()
                if (fileId == public) {
                    respond(bytes, HttpStatusCode.OK, headersOf("payloadencrypted", "False"))
                } else {
                    val cipher = KeyHeader(iv, SecureByteArray(aesKey.copyOf())).encryptDataAes(bytes)
                    respond(cipher, HttpStatusCode.OK, headersOf("payloadencrypted", "True"))
                }
            }
        }
    })

    private fun stored(fileId: Uuid, version: Long = 1L) = "$fileId v$version"

    private inner class Fixture(
        private val test: TestScope,
        val credentials: CredentialsManager,
        val owner: OdinId,
        val database: DatabaseManager,
        val eventBus: EventBus,
        val repository: OwnerSessionRepository,
        val newGateway: () -> ContactInfoGateway,
    ) {
        private val gateway = newGateway()

        suspend fun avatar(of: OdinId = owner) = gateway.avatarBytes(of)?.decodeToString()

        suspend fun land(vararg files: HomebaseFile) {
            val identityId = credentials.getActiveCredentials()!!.getIdentityId()
            files.forEach { database.land(identityId, it) }
        }

        /** Whether the own avatars on screen repaint when [file] lands on the live connection. */
        suspend fun repaintsOn(file: HomebaseFile): Boolean {
            val before = PublicAvatarRevisions.revisionOf(owner.domainName)
            land(file)
            eventBus.emit(BackendEvent.DataEvent.BatchReceived(profileDrive, listOf(file)))
            test.runCurrent()
            return PublicAvatarRevisions.revisionOf(owner.domainName) != before
        }
    }

    private suspend fun TestScope.fixture(): Fixture {
        val credentials = buildCredentials()
        val dbDispatcher = StandardTestDispatcher(testScheduler)
        val database = DatabaseManager({ JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY) }, dispatcher = dbDispatcher, readDispatcher = dbDispatcher)
        val eventBus = EventBus()
        val scope = backgroundScope + UnconfinedTestDispatcher(testScheduler)
        val files = FakeFileOperationsProvider(TestTempDirs.create("hb-own-picture-test"))
        val reader = OwnProfileReader(database, credentials, eventBus)
        val publicProfiles = PublicProfileProviderCached(http, files, scope)
        return Fixture(
            test = this,
            credentials = credentials,
            owner = credentials.getActiveCredentials()!!.domain,
            database = database,
            eventBus = eventBus,
            repository = OwnerSessionRepository(reader, publicProfiles, eventBus, scope),
            newGateway = {
                ContactInfoGateway(
                    contactRepository = { emptyContactRepository() },
                    publicProfiles = publicProfiles,
                    payloadReader = payloadReaderOver(http, credentials, files),
                    contactHeaders = { _, _ -> null },
                    ownPhoto = { odinId -> reader.read(odinId)?.photo },
                )
            },
        )
    }

    private fun photo(id: Uuid, version: Long = 1L, state: FileState = FileState.Active, acl: AccessControlList? = null, updated: Long = version) = ownProfileFile(
        id = id,
        type = ProfileAttributeTypes.PHOTO,
        data = mapOf(ProfileAttributeTypes.KEY_PROFILE_IMAGE to "prfl_key"),
        acl = acl ?: AccessControlList(
            requiredSecurityGroup = when (id) {
                onlyMe -> "owner"
                public -> "anonymous"
                else -> "connected"
            },
            circleIdList = listOf(Uuid.random().toString()).takeIf { id == limited },
        ),
        updated = updated,
        state = state,
        aesKey = aesKey,
        payloads = listOf(
            PayloadDescriptor(
                key = "prfl_key",
                contentType = "image/webp",
                iv = Base64Bytes(iv).takeIf { id != public },
                lastModified = version,
            ),
        ),
    )

    private fun bio(text: String, updated: Long) = ownProfileFile(
        id = bio,
        type = ProfileAttributeTypes.BIO_SUMMARY,
        data = mapOf(ProfileAttributeTypes.KEY_SHORT_BIO to text),
        acl = AccessControlList(requiredSecurityGroup = "anonymous"),
        updated = updated,
    )

    @Test
    fun `the only me picture is shown before the others`() = runTest {
        val f = fixture()
        f.land(photo(public), photo(limited), photo(connections), photo(onlyMe))

        assertEquals(stored(onlyMe), f.avatar())
        assertEquals(1, requests.size)
    }

    @Test
    fun `without an only me picture the one for all connections is shown`() = runTest {
        val f = fixture()
        f.land(photo(public), photo(limited), photo(connections))

        assertEquals(stored(connections), f.avatar())
    }

    @Test
    fun `with only a public picture that one is shown`() = runTest {
        val f = fixture()
        f.land(photo(public))

        assertEquals(stored(public), f.avatar())
    }

    @Test
    fun `a picture limited to a circle is not shown`() = runTest {
        val f = fixture()
        f.land(photo(public), photo(limited))

        assertEquals(stored(public), f.avatar())
    }

    @Test
    fun `a picture limited to named people is not shown`() = runTest {
        val f = fixture()
        val forSam = AccessControlList(requiredSecurityGroup = "connected", odinIdList = listOf(OdinId("sam.test.id")))
        f.land(photo(public), photo(limited, acl = forSam))

        assertEquals(stored(public), f.avatar())
    }

    @Test
    fun `with only a circle's picture on the device the public image is the answer`() = runTest {
        val f = fixture()
        f.land(photo(limited))

        assertEquals("from /pub/image ${f.owner}", f.avatar())
    }

    @Test
    fun `without a picture on the device the public image is the answer`() = runTest {
        assertEquals("from /pub/image test.homebase.id", fixture().avatar())
    }

    @Test
    fun `a picture that can't be read falls back to the public image`() = runTest {
        val f = fixture()
        f.land(photo(onlyMe))
        payloadStatus = HttpStatusCode.Forbidden

        assertEquals("from /pub/image ${f.owner}", f.avatar())
    }

    @Test
    fun `with no picture at all there are no bytes, so the initials show`() = runTest {
        publicStatus = HttpStatusCode.NotFound

        assertNull(fixture().avatar())
    }

    @Test
    fun `someone else's avatar is not the own picture`() = runTest {
        val f = fixture()
        f.land(photo(onlyMe))

        assertEquals("from /pub/image sam.test.id", f.avatar(OdinId("sam.test.id")))
    }

    @Test
    fun `signed out the public image is the answer`() = runTest {
        val f = fixture()
        f.land(photo(onlyMe))
        f.credentials.removeAllCredentials()

        assertEquals("from /pub/image ${f.owner}", f.avatar())
    }

    @Test
    fun `after it has been shown once a cold open without a network shows it`() = runTest {
        val f = fixture()
        f.land(photo(public), photo(onlyMe))
        f.avatar()
        offline = true

        assertEquals(stored(onlyMe), f.newGateway().avatarBytes(f.owner)?.decodeToString())
    }

    @Test
    fun `a new only me picture repaints the avatar`() = runTest {
        val f = fixture()
        f.land(photo(public))
        f.repository.load(f.owner)
        assertEquals(stored(public), f.avatar())

        assertEquals(true, f.repaintsOn(photo(onlyMe)))
        assertEquals(stored(onlyMe), f.avatar())
    }

    @Test
    fun `a replaced picture repaints the avatar with the new version`() = runTest {
        val f = fixture()
        f.land(photo(onlyMe))
        f.repository.load(f.owner)
        f.avatar()

        assertEquals(true, f.repaintsOn(photo(onlyMe, version = 2L)))
        assertEquals(stored(onlyMe, version = 2L), f.avatar())
    }

    @Test
    fun `a removed picture repaints the avatar with the next one, then with the public image`() = runTest {
        val f = fixture()
        f.land(photo(public), photo(onlyMe))
        f.repository.load(f.owner)
        f.avatar()

        assertEquals(true, f.repaintsOn(photo(onlyMe, version = 2L, state = FileState.Deleted)))
        assertEquals(stored(public), f.avatar())
        assertEquals(true, f.repaintsOn(photo(public, version = 2L, state = FileState.Deleted)))
        assertEquals("from /pub/image ${f.owner}", f.avatar())
    }

    @Test
    fun `a picture a sync round brought repaints the avatar`() = runTest {
        val f = fixture()
        f.repository.load(f.owner)
        val before = PublicAvatarRevisions.revisionOf(f.owner.domainName)

        f.land(photo(onlyMe))
        f.eventBus.emit(BackendEvent.DriveEvent.Stopped(profileDrive, totalCount = 1, result = BackendEvent.DriveResult.Completed))
        runCurrent()

        assertNotEquals(before, PublicAvatarRevisions.revisionOf(f.owner.domainName))
    }

    @Test
    fun `a change that leaves the shown picture as it is does not repaint the avatar`() = runTest {
        val f = fixture()
        f.land(photo(public), photo(onlyMe), bio("Ringbearer", updated = 1L))
        val before = PublicAvatarRevisions.revisionOf(f.owner.domainName)
        f.repository.load(f.owner)
        assertEquals(before, PublicAvatarRevisions.revisionOf(f.owner.domainName), "a start paints the picture once")

        assertEquals(false, f.repaintsOn(bio("Gardener's friend", updated = 2L)))
        assertEquals(false, f.repaintsOn(photo(public, version = 2L)))
        assertEquals(false, f.repaintsOn(photo(onlyMe, version = 1L, updated = 3L)))
    }
}
