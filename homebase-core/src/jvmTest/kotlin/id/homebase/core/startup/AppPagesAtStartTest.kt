package id.homebase.core.startup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.common.OdinId
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.AppClients
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import id.homebase.core.config.MINI_APPS
import id.homebase.core.config.photosLabeledDrive
import id.homebase.api.sync.DriveSyncManager
import id.homebase.core.di.allModules
import id.homebase.core.feed.FeedTestEnv
import id.homebase.core.ui.screens.contactbook.ContactBookViewModel
import id.homebase.core.ui.screens.email.EmailViewModel
import id.homebase.core.ui.screens.vault.VaultViewModel
import id.homebase.photobase.backup.MomentCopies
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.koin.core.Koin
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/** The app's frame builds these as it starts, on every platform; what only their own page shows is asked for when it opens. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppPagesAtStartTest {
    private val identity = OdinId("test.example.com")
    private val sent = mutableListOf<String>()
    private val http = HttpClient(MockEngine { request ->
        val app = request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ")
        synchronized(sent) { sent += "$app ${request.url.encodedPath.removePrefix("/api/v2")}" }
        respondError(HttpStatusCode.InternalServerError)
    })
    private val models = mutableListOf<ViewModel>()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun signedInToEveryApp(body: suspend (Koin) -> Unit) = runTest {
        val env = FeedTestEnv(this)
        env.login()
        val sessions = MINI_APPS.map { AppSession(it.app) }
        val signIns = AppSignIns(identity, MINI_APPS.associate { it.app.slug.lowercase() to AppSignIn(it.app.slug.lowercase(), Base64.encode(ByteArray(16) { 2 }), Base64.encode(ByteArray(32) { 3 })) })
        sessions.forEach { it.show(signIns) }
        val apps = AppClients(sessions.associate { it.app.slug to AppClient(it, http, env.fileOps, DriveFileProviderCached(http, env.credentialsManager, env.fileOps)) })
        val app = koinApplication(createEagerInstances = false) {
            modules(
                allModules + module {
                    single { http }
                    single { env.databaseManager }
                    single { env.credentialsManager }
                    single { env.eventBus }
                    single { env.outboxSync }
                    single { env.uploadService }
                    single { env.optimisticWriter }
                    single<FileOperationsProvider> { env.fileOps }
                    single<CoroutineScope> { env.scope }
                    single { env.userPreferences }
                    single { apps }
                },
            )
        }
        try {
            body(app.koin)
        } finally {
            models.forEach { it.viewModelScope.cancel() }
            app.close()
            env.close()
        }
    }

    private fun calls(route: String) = synchronized(sent) { sent.filter { route in it } }

    private suspend fun awaitCall(call: String) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { while (call !in synchronized(sent) { sent.toList() }) delay(10) }
    }

    // Long enough for a call the start would send on another thread.
    private suspend fun settled() = withContext(Dispatchers.Default) { delay(500) }

    @Test
    fun vaultsAndEmailsGrantsAreReadOnceTheirPageShows() = signedInToEveryApp { koin ->
        val vault = koin.get<VaultViewModel>().also { models += it }
        val email = koin.get<EmailViewModel>().also { models += it }
        // As the app's frame does, from the start.
        vault.viewModelScope.launch { vault.uiState.collect {} }
        email.viewModelScope.launch { email.uiState.collect {} }
        settled()

        assertEquals(emptyList(), calls("/auth/context"))
        assertEquals(1, calls("/mail/status").size, "the bar's Email icon waits for it")

        vault.viewModelScope.launch { vault.privateDrive.collect {} }
        awaitCall("vault /auth/context")
        email.viewModelScope.launch { email.privateDrive.collect {} }
        awaitCall("email /auth/context")
    }

    @Test
    fun whoCouldJoinACircleIsAskedEachTimeContactsOpens() = signedInToEveryApp { koin ->
        val contacts = koin.get<ContactBookViewModel>().also { models += it }
        settled()
        assertEquals(emptyList(), calls("/enrollment-candidates"))

        for (opened in 1..2) {
            contacts.resumed()
            settled()
            assertEquals(opened, calls("/enrollment-candidates").size)
        }
    }

    @Test
    fun photosBeingSetUpIsKnownWithoutReadingItsGrant() = signedInToEveryApp { koin ->
        val copies = koin.get<MomentCopies>()
        assertEquals(false, copies.setUp.first())

        koin.get<DriveSyncManager>().mountDrive(photosLabeledDrive.drive.alias, photosLabeledDrive.label)

        assertEquals(true, copies.setUp.first())
        assertEquals(emptyList(), calls("/auth/context"))
    }
}
