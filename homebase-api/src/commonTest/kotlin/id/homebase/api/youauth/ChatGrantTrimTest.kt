package id.homebase.api.youauth

import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.profile.FakeFileOperationsProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class ChatGrantTrimTest {
    private val http = HttpClient(MockEngine { respondError(HttpStatusCode.NotImplemented) })
    private val vault = TargetDrive(Uuid.random(), Uuid.random())
    private val photos = TargetDrive(Uuid.random(), Uuid.random())
    private val photosSecond = TargetDrive(Uuid.random(), Uuid.random())

    @AfterTest
    fun close() = http.close()

    private fun client(slug: String, vararg drives: TargetDrive) = AppSession(HomebaseApp(slug, Uuid.random(), drives.toList())).let {
        AppClient(it, http, FakeFileOperationsProvider(), DriveFileProviderCached(http, it.credentials, FakeFileOperationsProvider()))
    }

    private val appDrives = run {
        val v = client("vault", vault)
        val p = client("photos", photos, photosSecond)
        AppDrives(listOf(vault to v, photos to p, photosSecond to p))
    }

    private val signedInAgain = MutableSharedFlow<Unit>()
    private val dropped = mutableListOf<Set<Uuid>>()

    private fun TestScope.trim(fail: Boolean = false) = ChatGrantTrim(appDrives, { ids ->
        dropped += ids.toSet()
        if (fail) error("refused")
    }, signedInAgain, backgroundScope)

    @Test
    fun everyMiniAppsDriveIsDroppedAtStartAndAfterEachSignInAgain() = runTest {
        val trim = trim()
        runCurrent()

        trim.dropNow()
        runCurrent()
        signedInAgain.emit(Unit)
        runCurrent()

        val all = setOf(vault.alias, photos.alias, photosSecond.alias)
        assertEquals(listOf(all, all), dropped)
    }

    @Test
    fun aFailureIsTriedAgainAtTheNextSignInAgain() = runTest {
        val trim = trim(fail = true)
        runCurrent()

        trim.dropNow()
        runCurrent()
        signedInAgain.emit(Unit)
        runCurrent()

        assertEquals(2, dropped.size)
    }

    @Test
    fun withNoMiniAppsNothingIsSent() = runTest {
        ChatGrantTrim(AppDrives(), { dropped += it.toSet() }, signedInAgain, backgroundScope).dropNow()
        runCurrent()

        assertEquals(emptyList(), dropped)
    }
}
