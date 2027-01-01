@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.api.client.auth

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.TestTempDirs
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.profile.FakeFileOperationsProvider
import id.homebase.api.client.profile.OwnProfileReader
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.PublicProfileProviderCached
import id.homebase.api.client.profile.land
import id.homebase.api.client.profile.ownProfileFile
import id.homebase.api.common.OdinId
import id.homebase.api.sync.buildCredentials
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** The signed-in user's name comes from the Profile drive's files in the device's database. */
class OwnerSessionOwnNameTest {

    private val profileDrive = SystemDriveConstants.profileDrive.alias
    private val publicNameId = Uuid.parse("aaaaaaaa-0000-0000-0000-000000000001")
    private val connectionsNameId = Uuid.parse("bbbbbbbb-0000-0000-0000-000000000002")

    private val requests = mutableListOf<String>()

    private class Fixture(
        val repository: OwnerSessionRepository,
        val database: DatabaseManager,
        val eventBus: EventBus,
        val owner: OdinId,
        val identityId: Uuid,
    )

    private suspend fun TestScope.fixture(): Fixture {
        val credentials = buildCredentials()
        val signedIn = credentials.getActiveCredentials()!!
        val dbDispatcher = StandardTestDispatcher(testScheduler)
        val database = DatabaseManager({ JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY) }, dispatcher = dbDispatcher, readDispatcher = dbDispatcher)
        val eventBus = EventBus()
        val scope = backgroundScope + UnconfinedTestDispatcher(testScheduler)
        val http = HttpClient(MockEngine { request ->
            requests += request.url.toString()
            respond("", HttpStatusCode.NotFound)
        })
        val publicProfiles = PublicProfileProviderCached(http, FakeFileOperationsProvider(TestTempDirs.create("hb-own-name-test")), scope)
        val repository = OwnerSessionRepository(OwnProfileReader(database, credentials, eventBus), publicProfiles, eventBus, scope)
        return Fixture(repository, database, eventBus, signedIn.domain, signedIn.getIdentityId())
    }

    private fun nameFile(
        displayName: String = "Frodo Baggins",
        given: String = "Frodo",
        surname: String = "Baggins",
        group: String = "anonymous",
        id: Uuid = publicNameId,
        updated: Long = 1L,
    ) = ownProfileFile(
        id = id,
        type = ProfileAttributeTypes.NAME,
        data = mapOf(
            ProfileAttributeTypes.KEY_DISPLAY_NAME to displayName,
            ProfileAttributeTypes.KEY_GIVEN_NAME to given,
            ProfileAttributeTypes.KEY_SURNAME to surname,
        ),
        acl = AccessControlList(requiredSecurityGroup = group),
        updated = updated,
    )

    private suspend fun Fixture.land(file: HomebaseFile) = database.land(identityId, file)

    @Test
    fun `the name comes from the profile drive on the device and nothing is requested`() = runTest {
        val f = fixture()
        f.land(nameFile())

        f.repository.load(f.owner)

        val session = f.repository.user.value
        assertEquals("Frodo Baggins", session?.displayName)
        assertEquals("Frodo", session?.firstName)
        assertEquals("Baggins", session?.surName)
        assertEquals("Frodo Baggins", session?.ownName)
        assertEquals(emptyList(), requests)
    }

    @Test
    fun `the public name is shown when there is also a name for connections`() = runTest {
        val f = fixture()
        f.land(nameFile("Mr Underhill", "Mr", "Underhill"))
        f.land(nameFile(group = "connected", id = connectionsNameId))

        f.repository.load(f.owner)

        assertEquals("Mr Underhill", f.repository.user.value?.displayName)
    }

    @Test
    fun `with only a name for connections the session carries the domain`() = runTest {
        val f = fixture()
        f.land(nameFile(group = "connected", id = connectionsNameId))

        f.repository.load(f.owner)

        assertEquals(f.owner.toString(), f.repository.user.value?.displayName)
        assertNull(f.repository.user.value?.ownName)
    }

    @Test
    fun `a socket batch on the profile drive updates the name`() = runTest {
        val f = fixture()
        f.land(nameFile())
        f.repository.load(f.owner)

        val renamed = nameFile("Frodo of the Nine Fingers", surname = "Nine-Fingers", updated = 2L)
        f.land(renamed)
        f.eventBus.emit(BackendEvent.DataEvent.BatchReceived(profileDrive, listOf(renamed)))
        runCurrent()

        assertEquals("Frodo of the Nine Fingers", f.repository.user.value?.displayName)
        assertEquals("Nine-Fingers", f.repository.user.value?.surName)
    }

    @Test
    fun `a sync round that brought files to the profile drive updates the name`() = runTest {
        val f = fixture()
        f.repository.load(f.owner)

        f.land(nameFile())
        f.eventBus.emit(BackendEvent.DriveEvent.Stopped(profileDrive, totalCount = 1, result = BackendEvent.DriveResult.Completed))
        runCurrent()

        assertEquals("Frodo Baggins", f.repository.user.value?.displayName)
    }

    @Test
    fun `nothing else reads again`() = runTest {
        val f = fixture()
        f.repository.load(f.owner)
        f.land(nameFile())
        val contactDrive = SystemDriveConstants.contactDrive.alias

        f.eventBus.emit(BackendEvent.DataEvent.BatchReceived(contactDrive, emptyList()))
        f.eventBus.emit(BackendEvent.DriveEvent.Stopped(contactDrive, totalCount = 3, result = BackendEvent.DriveResult.Completed))
        f.eventBus.emit(BackendEvent.DriveEvent.Stopped(profileDrive, totalCount = 0, result = BackendEvent.DriveResult.Completed))
        runCurrent()

        assertEquals(f.owner.toString(), f.repository.user.value?.displayName)
    }

    @Test
    fun `with no name attribute the session carries the domain and nothing is requested`() = runTest {
        val f = fixture()

        f.repository.load(f.owner)

        val session = f.repository.user.value
        assertEquals(f.owner, session?.odinId)
        assertEquals(f.owner.toString(), session?.displayName)
        assertNull(session?.firstName)
        assertNull(session?.surName)
        assertNull(session?.ownName)
        assertEquals(emptyList(), requests)
    }

    @Test
    fun `a load for another identity replaces the session`() = runTest {
        val f = fixture()
        f.land(nameFile())
        f.repository.load(f.owner)
        val sam = OdinId("sam.test.id")

        f.repository.load(sam)

        assertEquals(sam, f.repository.user.value?.odinId)
    }

    @Test
    fun `a load still reading at sign-out does not bring the session back`() = runTest {
        val f = fixture()
        f.land(nameFile())

        val loading = launch(UnconfinedTestDispatcher(testScheduler)) { f.repository.load(f.owner) }
        f.repository.clear()
        loading.join()

        assertNull(f.repository.user.value)
    }
}
