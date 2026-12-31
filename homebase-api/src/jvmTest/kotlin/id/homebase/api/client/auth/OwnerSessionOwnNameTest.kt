@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.api.client.auth

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.TestTempDirs
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.profile.FakeFileOperationsProvider
import id.homebase.api.client.profile.OwnProfileReader
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileProvider
import id.homebase.api.client.profile.PublicProfileProviderCached
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * The signed-in user's name comes from the Profile drive's files in the device's database. The
 * server here would answer every request with another name, so a request shows twice: in
 * [requests] and in the name.
 */
class OwnerSessionOwnNameTest {

    private val frodo = OdinId("frodo.test.id")
    private val profileDrive = SystemDriveConstants.profileDrive.alias

    // ApiCredentials.getIdentityId() is a fixed value; seeded rows must carry the same one.
    private val identityId = Uuid.parse("7b1be23b-48bb-4304-bc7b-db5910c09a92")

    private val requests = mutableListOf<String>()

    private val serverSiteData = """
        [{"name":"name","files":[{"header":{"fileMetadata":{"appData":{"content":
        "{\"data\":{\"displayName\":\"From The Server\",\"givenName\":\"From\",\"surname\":\"Server\"}}"}}}}]}]
    """.trimIndent()

    private class Fixture(val repository: OwnerSessionRepository, val database: DatabaseManager, val eventBus: EventBus)

    private suspend fun TestScope.fixture(): Fixture {
        val credentials = CredentialsManager().apply {
            val creds = ApiCredentials.create(frodo, "test-token", SecureByteArray("0123456789abcdef".encodeToByteArray()))
            storeCredentials(creds)
            setActiveCredentials(creds)
        }
        val dbDispatcher = StandardTestDispatcher(testScheduler)
        val database = DatabaseManager({ JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY) }, dispatcher = dbDispatcher, readDispatcher = dbDispatcher)
        val eventBus = EventBus()
        val scope = backgroundScope + UnconfinedTestDispatcher(testScheduler)
        val http = HttpClient(MockEngine { request ->
            requests += request.url.toString()
            respond(serverSiteData, HttpStatusCode.OK)
        })
        val publicProfiles = PublicProfileProviderCached(http, FakeFileOperationsProvider(TestTempDirs.create("hb-own-name-test")), scope)
        val repository = OwnerSessionRepository(OwnProfileReader(database, credentials, eventBus), publicProfiles, eventBus, scope)
        return Fixture(repository, database, eventBus)
    }

    private fun nameFile(id: Uuid, displayName: String, given: String, surname: String, group: String) = HomebaseFile(
        fileId = id,
        driveId = profileDrive,
        fileState = FileState.Active,
        fileSystemType = FileSystemType.Standard,
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        fileMetadata = FileMetadata(
            versionTag = Uuid.random(),
            appData = AppFileMetaData(
                uniqueId = id,
                fileType = ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE,
                content = buildJsonObject {
                    put("type", ProfileAttributeTypes.NAME)
                    putJsonObject("data") {
                        put(ProfileAttributeTypes.KEY_DISPLAY_NAME, displayName)
                        put(ProfileAttributeTypes.KEY_GIVEN_NAME, given)
                        put(ProfileAttributeTypes.KEY_SURNAME, surname)
                    }
                }.toString(),
            ),
        ),
        serverMetadata = ServerMetadata(accessControlList = AccessControlList(requiredSecurityGroup = group)),
    )

    // The index keeps a row unless the incoming one is newer.
    private suspend fun DatabaseManager.land(file: HomebaseFile, modified: Long = 1L) {
        driveMainIndex.upsertDriveMainIndex(
            identityId = identityId,
            driveId = file.driveId,
            fileId = file.fileId,
            uniqueId = file.fileMetadata.appData.uniqueId,
            globalTransitId = null,
            groupId = null,
            senderId = null,
            originalAuthor = null,
            fileType = ProfileProvider.PROFILE_ATTRIBUTE_FILE_TYPE.toLong(),
            dataType = 0L,
            archivalStatus = 0L,
            fileState = 1L,
            historyStatus = 0L,
            userDate = 1L,
            created = 1L,
            modified = modified,
            fileSystemType = 0L,
            jsonHeader = OdinSystemSerializer.serialize(file),
        )
    }

    private val publicNameId = Uuid.parse("aaaaaaaa-0000-0000-0000-000000000001")
    private val connectionsNameId = Uuid.parse("bbbbbbbb-0000-0000-0000-000000000002")

    @Test
    fun `the name comes from the profile drive on the device and nothing is requested`() = runTest {
        val f = fixture()
        f.database.land(nameFile(publicNameId, "Frodo Baggins", "Frodo", "Baggins", "anonymous"))

        f.repository.load(frodo)

        val session = f.repository.user.value
        assertEquals("Frodo Baggins", session?.displayName)
        assertEquals("Frodo", session?.firstName)
        assertEquals("Baggins", session?.surName)
        assertEquals("Frodo Baggins", session?.ownName)
        assertEquals(emptyList(), requests)
    }

    @Test
    fun `a name for connections wins over the public one`() = runTest {
        val f = fixture()
        f.database.land(nameFile(publicNameId, "Mr Underhill", "Mr", "Underhill", "anonymous"))
        f.database.land(nameFile(connectionsNameId, "Frodo Baggins", "Frodo", "Baggins", "connected"))

        f.repository.load(frodo)

        assertEquals("Frodo Baggins", f.repository.user.value?.displayName)
        assertEquals("Frodo", f.repository.user.value?.firstName)
    }

    @Test
    fun `a socket batch on the profile drive updates the name`() = runTest {
        val f = fixture()
        f.database.land(nameFile(publicNameId, "Frodo Baggins", "Frodo", "Baggins", "anonymous"))
        f.repository.load(frodo)

        val renamed = nameFile(publicNameId, "Frodo of the Nine Fingers", "Frodo", "Nine-Fingers", "anonymous")
        f.database.land(renamed, modified = 2L)
        f.eventBus.emit(BackendEvent.DataEvent.BatchReceived(profileDrive, listOf(renamed)))
        runCurrent()

        assertEquals("Frodo of the Nine Fingers", f.repository.user.value?.displayName)
        assertEquals("Nine-Fingers", f.repository.user.value?.surName)
        assertEquals(emptyList(), requests)
    }

    @Test
    fun `a sync round that brought files to the profile drive updates the name`() = runTest {
        val f = fixture()
        f.repository.load(frodo)

        f.database.land(nameFile(publicNameId, "Frodo Baggins", "Frodo", "Baggins", "anonymous"))
        f.eventBus.emit(BackendEvent.DriveEvent.Stopped(profileDrive, totalCount = 1, result = BackendEvent.DriveResult.Completed))
        runCurrent()

        assertEquals("Frodo Baggins", f.repository.user.value?.displayName)
        assertEquals(emptyList(), requests)
    }

    @Test
    fun `nothing else reads again`() = runTest {
        val f = fixture()
        f.repository.load(frodo)
        f.database.land(nameFile(publicNameId, "Frodo Baggins", "Frodo", "Baggins", "anonymous"))
        val contactDrive = SystemDriveConstants.contactDrive.alias

        f.eventBus.emit(BackendEvent.DataEvent.BatchReceived(contactDrive, emptyList()))
        f.eventBus.emit(BackendEvent.DriveEvent.Stopped(contactDrive, totalCount = 3, result = BackendEvent.DriveResult.Completed))
        f.eventBus.emit(BackendEvent.DriveEvent.Stopped(profileDrive, totalCount = 0, result = BackendEvent.DriveResult.Completed))
        f.eventBus.emit(BackendEvent.ConnectionOnline)
        runCurrent()

        assertEquals(frodo.toString(), f.repository.user.value?.displayName)
        assertEquals(emptyList(), requests)
    }

    @Test
    fun `with no name attribute the session carries the address and nothing is requested`() = runTest {
        val f = fixture()

        f.repository.load(frodo)

        val session = f.repository.user.value
        assertEquals(frodo, session?.odinId)
        assertEquals(frodo.toString(), session?.displayName)
        assertNull(session?.firstName)
        assertNull(session?.surName)
        assertNull(session?.ownName)
        assertEquals(emptyList(), requests)
    }

    @Test
    fun `a load still reading at sign-out does not bring the session back`() = runTest {
        val f = fixture()
        f.database.land(nameFile(publicNameId, "Frodo Baggins", "Frodo", "Baggins", "anonymous"))

        val loading = launch(UnconfinedTestDispatcher(testScheduler)) { f.repository.load(frodo) }
        f.repository.clear()
        loading.join()

        assertNull(f.repository.user.value)
    }
}
