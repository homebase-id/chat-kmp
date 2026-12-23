package id.homebase.api.youauth

import id.homebase.api.client.UnauthorizedException
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.connections.ConnectionNetworkProvider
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
    fun anAppGivesAccessOnlyOnItsOwnSignIn_andTakesItAwayOnChatsWhileNotSignedIn() = runTest {
        val location = client("location")
        val chat = ConnectionNetworkProvider(http, CredentialsManager())

        assertFailsWith<AppNotSignedIn> { location.changeCircle(chat, takesAway = false) { this } }
        assertSame(chat, location.changeCircle(chat, takesAway = true) { this })

        // A locked start hadn't read it: it's loaded first.
        location.session.loadAgain = { location.session.show(AppSignIns(OdinId("frodo.test"), mapOf("location" to signIn("a")))) }
        assertSame(location.connections, location.changeCircle(chat, takesAway = false) { this })
        assertSame(location.connections, location.changeCircle(chat, takesAway = true) { this })
        assertSame(location, AppClients(mapOf("location" to location)).find(location.session.app.id))
    }

    @Test
    fun aRefusedTokenSignsTheAppOut_andARemovalGoesOnChatsInstead() = runTest {
        val refusing = HttpClient(MockEngine { respondError(HttpStatusCode.Unauthorized) })
        val location = AppSession(HomebaseApp("location", Uuid.random(), listOf(drive))).let {
            AppClient(it, refusing, FakeFileOperationsProvider(), DriveFileProviderCached(refusing, it.credentials, FakeFileOperationsProvider()))
        }
        location.session.show(AppSignIns(OdinId("frodo.test"), mapOf("location" to signIn("a"))))

        val chat = ConnectionNetworkProvider(http, CredentialsManager())
        assertFailsWith<UnauthorizedException> { location.changeCircle(chat, takesAway = false) { throw UnauthorizedException() } }
        assertEquals(false, location.session.signedIn)

        location.session.show(AppSignIns(OdinId("frodo.test"), mapOf("location" to signIn("b"))))
        assertSame(chat, location.changeCircle(chat, takesAway = true) { if (this === location.connections) throw UnauthorizedException() else this })
        assertEquals(false, location.session.signedIn)

        // Signed out by another removal while this one was under way: its token is gone, not refused.
        location.session.show(AppSignIns(OdinId("frodo.test"), mapOf("location" to signIn("c"))))
        val removed = location.changeCircle(chat, takesAway = true) {
            if (this === location.connections) { location.session.show(null); error("no credentials") } else this
        }
        assertSame(chat, removed)
        refusing.close()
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
