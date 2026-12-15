package id.homebase.api.youauth

import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.profile.FakeFileOperationsProvider
import id.homebase.api.common.OdinId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.uuid.Uuid

class AppDrivesTest {
    private val http = HttpClient(MockEngine { respondError(HttpStatusCode.NotImplemented) })
    private val drive = TargetDrive(Uuid.random(), Uuid.random())

    @AfterTest
    fun close() = http.close()

    private fun client(slug: String) = AppSession(HomebaseApp(slug, Uuid.random(), listOf(drive))).let {
        AppClient(it, http, FakeFileOperationsProvider(), DriveFileProviderCached(http, it.credentials, FakeFileOperationsProvider()))
    }

    private fun signIn(token: String) = AppSignIn(token, Base64.encode(ByteArray(16) { 7 }), Base64.encode(ByteArray(16) { 9 }))

    @Test
    fun aDriveIsItsAppsWhetherOrNotTheAppIsSignedIn() = runTest {
        val location = client("location")
        val drives = AppDrives(listOf(drive to location))
        assertSame(location, drives.appOf(drive.alias))

        location.session.show(AppSignIns(OdinId("frodo.test"), mapOf("location" to signIn("a"))))
        assertSame(location, drives.appOf(drive.alias))
        assertNull(drives.appOf(Uuid.random()))
    }

    @Test
    fun aSharedDriveIsItsAppsOnlyOnceTheAppIsSignedIn() = runTest {
        val contacts = client("contacts")
        val drives = AppDrives(listOf(drive to contacts), sharedUntilSignedIn = setOf(drive.alias))
        assertNull(drives.appOf(drive.alias))

        contacts.session.show(AppSignIns(OdinId("frodo.test"), mapOf("contacts" to signIn("a"))))
        assertSame(contacts, drives.appOf(drive.alias))
    }

    @Test
    fun aDriveHasOneOwningApp() {
        assertFailsWith<IllegalArgumentException> { AppDrives(listOf(drive to client("location"), drive to client("vault"))) }
    }

    // As a new sign-in replacing one that still holds: its drive's sign-in changes all the same.
    @Test
    fun aNewSignInIsSeenWhileTheAppStaysSignedIn() = runTest {
        val session = client("location").session
        session.show(AppSignIns(OdinId("frodo.test"), mapOf("location" to signIn("a"))))
        assertEquals("a", session.signIn.value)

        session.show(AppSignIns(OdinId("frodo.test"), mapOf("location" to signIn("b"))))
        assertEquals("b", session.signIn.value)
    }
}
