package id.homebase.core.startup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import id.homebase.core.config.CONTACTS_APP
import id.homebase.core.config.MINI_APPS
import id.homebase.core.config.photosLabeledDrive
import id.homebase.api.sync.DriveSyncManager
import id.homebase.core.feed.FeedTestEnv
import id.homebase.core.feed.recording
import id.homebase.core.sync.REGISTRY_UNIQUE_ID
import id.homebase.core.ui.screens.contactbook.ContactBookViewModel
import id.homebase.core.ui.screens.email.EmailViewModel
import id.homebase.core.ui.screens.vault.VaultStream
import id.homebase.core.ui.screens.vault.VaultViewModel
import id.homebase.photobase.backup.MomentCopies
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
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

/** The app's frame builds these as it starts, on every platform; what only their own page shows is asked for when it opens. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppPagesAtStartTest {
    private val sent = mutableListOf<Pair<String, String?>>()
    private val sessions = MINI_APPS.map { AppSession(it.app) }
    private val models = mutableListOf<ViewModel>()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private suspend fun signIn(time: Int = 1) {
        val signIns = sessions.associate { it.app.slug.lowercase() to AppSignIn("${it.app.slug.lowercase()}-$time", Base64.encode(ByteArray(16) { 2 }), Base64.encode(ByteArray(32) { 3 })) }
        sessions.forEach { it.show(AppSignIns(OdinId("test.example.com"), signIns)) }
    }

    private fun signedInToEveryApp(body: suspend CoroutineScope.(Koin) -> Unit) = runTest {
        val env = FeedTestEnv(this)
        env.login()
        signIn()
        val http = recording(sent)
        env.withApp(chatHttp = http, appHttp = http, signedIn = sessions) { koin ->
            try {
                this@runTest.body(koin)
            } finally {
                models.forEach { it.viewModelScope.cancel() }
            }
        }
    }

    /** The sign-ins it was asked on. */
    private fun calls(route: String) = synchronized(sent) { sent.filter { (path, _) -> route in path }.map { it.second?.removePrefix("Bearer ") } }

    private suspend fun awaitCall(route: String, on: String, times: Int = 1) = withContext(Dispatchers.Default) {
        withTimeout(10_000) { while (calls(route).count { it == on } < times) delay(10) }
    }

    // For a call that mustn't come: long enough for one the start would send on another thread.
    private suspend fun settled() = withContext(Dispatchers.Default) { delay(500) }

    @Test
    fun vaultsAndEmailsGrantsAreReadOnceTheirPageShows() = signedInToEveryApp { koin ->
        val vault = koin.get<VaultViewModel>().also { models += it }
        val email = koin.get<EmailViewModel>().also { models += it }
        // As the app's frame does, from the start.
        vault.viewModelScope.launch { vault.uiState.collect {} }
        email.viewModelScope.launch { email.uiState.collect {} }
        // The bar's Email icon waits for it.
        awaitCall("/mail/status", on = "test-token")
        settled()

        assertEquals(emptyList(), calls("/auth/context"))

        vault.viewModelScope.launch { vault.privateDrive.collect {} }
        awaitCall("/auth/context", on = "vault-1")
        email.viewModelScope.launch { email.privateDrive.collect {} }
        awaitCall("/auth/context", on = "email-1")
    }

    @Test
    fun vaultAsksTheServerForNoDriveList() = signedInToEveryApp { koin ->
        val vault = koin.get<VaultViewModel>().also { models += it }
        vault.viewModelScope.launch { vault.uiState.collect {} }
        koin.get<VaultStream>().loadAll()
        vault.uiState.first { !it.isLoading }
        settled()

        assertEquals(emptyList(), calls("/files/by-uid/$REGISTRY_UNIQUE_ID"))
    }

    @Test
    fun whoCouldJoinACircleIsAskedEachTimeContactsOpens() = signedInToEveryApp { koin ->
        val contacts = koin.get<ContactBookViewModel>().also { models += it }
        settled()
        assertEquals(emptyList(), calls("/enrollment-candidates"))

        for (opened in 1..2) {
            contacts.opened()
            awaitCall("/enrollment-candidates", on = "${CONTACTS_APP.slug.lowercase()}-1", times = opened)
        }
    }

    @Test
    fun photosBeingSetUpIsKnownWithoutReadingItsGrant() = signedInToEveryApp { koin ->
        val copies = koin.get<MomentCopies>()
        assertEquals(false, copies.setUp.first())

        koin.get<DriveSyncManager>().mountDrive(photosLabeledDrive.drive.alias, photosLabeledDrive.label)

        assertEquals(true, copies.setUp.first())

        // The same answer again: the new sign-in may open a drive the last one couldn't.
        val told = Channel<Boolean>(Channel.UNLIMITED)
        val listening = launch { copies.setUp.collect(told::send) }
        assertEquals(true, told.receive())
        signIn(time = 2)
        assertEquals(true, told.receive())
        listening.cancel()

        sessions.forEach { it.show(null) }
        assertEquals(false, copies.setUp.first(), "signed out of Photos")
        sessions.forEach { it.forget() }
        assertEquals(true, copies.setUp.first(), "not read yet, as after a start with a locked keychain")
        assertEquals(emptyList(), calls("/auth/context"))
    }
}
