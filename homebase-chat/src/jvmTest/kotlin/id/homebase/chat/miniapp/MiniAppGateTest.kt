package id.homebase.chat.miniapp

import id.homebase.api.client.FailureKind
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.sync.FirstSync
import id.homebase.api.youauth.AppPermissionType
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.PermissionExtensionConfig
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.api.youauth.TargetDriveAccessRequest
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import id.homebase.resources.MR
import id.homebase.resources.mini_app_try_again
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.net.UnknownHostException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

@OptIn(ExperimentalAtomicApi::class)
class MiniAppGateTest {
    private val driveAlias = "1f2c3d4e5a6b7c8d9e0f1a2b3c4d5e6f"
    private val driveType = "0a1b2c3d4e5f60718293a4b5c6d7e8f9"
    private val config = PermissionExtensionConfig(
        appId = "0c3f4e5a6b7c8d9e0f1a2b3c4d5e6f70",
        appName = "Test App",
        drives = listOf(
            TargetDriveAccessRequest(alias = driveAlias, type = driveType, name = "Test drive", description = "Test drive", permissions = listOf(DrivePermission.Read)),
        ),
        permissions = listOf(AppPermissionType.ReadConnections),
        returnUrl = { "https://return.example.com" },
        requester = "test",
    )
    private val grant = """{ "permissionedDrive": { "drive": { "alias": "$driveAlias", "type": "$driveType" }, "permission": "read" } }"""

    @Volatile private var answer = Answer.Granted
    private enum class Answer { Granted, Missing, Fails, Offline, DriveOnly }

    @Volatile private var slow = 0L

    private val engine = MockEngine {
        val answer = answer
        delay(slow)
        if (answer == Answer.Fails) return@MockEngine respondError(HttpStatusCode.ServiceUnavailable)
        if (answer == Answer.Offline) {
            unreached.incrementAndFetch()
            throw UnknownHostException("me.example.com")
        }
        val grants = if (answer == Answer.Missing) "" else grant
        val keys = if (answer == Answer.Granted) "${AppPermissionType.ReadConnections.value}" else ""
        val body = """{ "caller": { "odinId": "me.example.com", "securityLevel": "app" }, "permissionContext": { "permissionGroups": [ { "driveGrants": [ $grants ], "permissionSet": { "keys": [ $keys ] } } ] } }"""
        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    }
    private val checks get() = engine.requestHistory.size
    private val unreached = AtomicInt(0)

    private val signIn = object : MiniAppSignIn {
        override val needsSetUp = MutableStateFlow(true)
        override val token = MutableStateFlow<String?>(null)
        var setUps = 0
        val opened = AtomicInt(0)
        val closed = AtomicInt(0)
        override val failed = MutableStateFlow(false)
        override fun signInAgain() = Unit
        val used = AtomicInt(0)
        override fun used() {
            used.incrementAndFetch()
        }
        override fun closed() {
            closed.incrementAndFetch()
        }
        val withdrawnOn = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun opened() {
            opened.incrementAndFetch()
        }
        override fun press(action: suspend () -> Unit) {
            if (needsSetUp.value) {
                setUps++
                signIn(true)
            }
            runBlocking { action() }
        }
        override fun withdraw() {
            withdrawnOn += Thread.currentThread().name
        }
    }

    private fun signIn(signed: Boolean, token: String = "a") {
        signIn.token.value = token.takeIf { signed }
        signIn.needsSetUp.value = !signed
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val eventBus = EventBus()
    private val online = MutableStateFlow(false)
    private val mounts = AtomicInt(0)
    private val notInstalled = AtomicInt(0)

    // One thread, as Main is: a gate driving the permission check from another shows in [onMain].
    private val main = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, MAIN) }.asCoroutineDispatcher()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(main)

    @AfterTest
    fun tearDown() {
        // The permission checks run on Main: all done before Main is reset.
        runBlocking {
            scope.coroutineContext.job.cancelAndJoin()
        }
        Dispatchers.resetMain()
        main.close()
    }

    private val credentials = CredentialsManager()

    private suspend fun signInWith(token: String) =
        credentials.setActiveCredentials(ApiCredentials.create(OdinId("me.example.com"), token, SecureByteArray(ByteArray(16) { 1 })))

    private suspend fun gate(
        ownDrive: TargetDrive? = null,
        opened: Boolean = true,
        onDevice: suspend () -> Boolean = { false },
        // [ownDrive] on this device: whether it's mounted now, and whether a 403 has taken it. Without it, a drive the grant
        // always reads stands in, mounted from the start.
        mounted: () -> Boolean = { true },
        denied: Flow<Boolean> = MutableStateFlow(false),
        driveSync: MutableStateFlow<FirstSync> = MutableStateFlow(FirstSync.Ended),
        read: suspend () -> Unit = {},
        syncDrives: suspend () -> Unit = {},
        mount: suspend () -> Unit = { mounts.incrementAndFetch() },
    ): MiniAppGate {
        signInWith("app-token")
        return MiniAppGate(
            MiniAppGrant(SecurityContextProvider(HttpClient(engine), credentials), credentials, eventBus, config, online), signIn, scope,
            mounts = listOf(MiniAppDrive(ownDrive ?: TargetDrive(Uuid.random(), Uuid.random()), mounted, denied, onDevice, mount)),
            onNotInstalled = { notInstalled.incrementAndFetch() },
            driveSync = driveSync, driveSyncNow = driveSync.value, read = read, syncDrives = syncDrives,
        )
            .also { if (opened) it.start() }
    }

    private suspend fun MiniAppGate.reaches(check: (MiniAppGateState) -> Boolean) = withTimeout(10.seconds) { state.first(check) }

    private suspend fun waitFor(what: String, condition: () -> Boolean) = withTimeout(10.seconds) {
        while (!condition()) delay(20)
        assertTrue(condition(), what)
    }

    @Test
    fun theFirstSyncsEndIsHeardOnceWhatItWroteIsRead() = runBlocking<Unit> {
        val sync = MutableStateFlow<FirstSync>(FirstSync.Running)
        val reading = CompletableDeferred<Unit>()
        val reads = AtomicInt(0)
        val gate = gate(opened = false, driveSync = sync, read = { reads.incrementAndFetch(); reading.await() })
        assertEquals(FirstSync.Running, gate.firstSync.value, "known from the start")

        sync.value = FirstSync.Ended
        waitFor("reading") { reads.load() == 1 }
        delay(100)
        assertEquals(FirstSync.Running, gate.firstSync.value)

        reading.complete(Unit)
        withTimeout(10.seconds) { gate.firstSync.first { it == FirstSync.Ended } }
    }

    @Test
    fun aDriveNotMountedYetIsStillComingWhileTheAppIsTurnedOnHere() = runBlocking<Unit> {
        val sync = MutableStateFlow<FirstSync>(FirstSync.NotMounted)
        signIn(true)
        val gate = gate(driveSync = sync)
        suspend fun hears(expected: FirstSync) = withTimeout(10.seconds) { gate.firstSync.first { it == expected } }

        gate.reaches { it.installed == true }
        hears(FirstSync.Running)
        sync.value = FirstSync.Failed(FailureKind.Server)
        hears(FirstSync.Failed(FailureKind.Server))
        sync.value = FirstSync.Ended
        hears(FirstSync.Ended)

        // Nothing to wait for: the dialog asks for the access first.
        sync.value = FirstSync.NotMounted
        answer = Answer.Missing
        gate.retry()
        gate.reaches { it.missing }
        hears(FirstSync.Ended)

        answer = Answer.Offline
        gate.retry()
        hears(FirstSync.Failed(FailureKind.Network))
    }

    @Test
    fun tryingAgainSyncsTheDrivesAndChecksTheGrantAgain() = runBlocking<Unit> {
        val again = AtomicInt(0)
        signIn(true)
        val gate = gate(syncDrives = { again.incrementAndFetch() })
        gate.reaches { it.granted }
        val before = checks

        gate.syncAgain()

        waitFor("synced again") { again.load() == 1 }
        waitFor("checked again") { checks > before }
    }

    @Test
    fun withoutASignInItShowsTheSetUpAndAsksNothing() = runBlocking<Unit> {
        val gate = gate()

        gate.reaches { it.step == MiniAppStep.SetUp }

        assertEquals(0, checks)
        assertEquals(1, notInstalled.load())
        assertFalse(gate.state.value.checkFailed)
    }

    @Test
    fun aStoredSignInNotReadYetIsChecking() = runBlocking<Unit> {
        signIn.needsSetUp.value = false
        val gate = gate()
        delay(300)

        assertEquals(MiniAppStep.Checking, gate.state.value.step)
        assertEquals(0, checks, "nothing to check with yet")
    }

    @Test
    fun installedWithEverythingGrantedShowsTheContentAndMountsOnce() = runBlocking<Unit> {
        signIn(true)
        val gate = gate()

        gate.reaches { it.step == MiniAppStep.Installed && it.granted }
        waitFor("mounted") { mounts.load() == 1 }
        assertFalse(gate.state.value.asking)

        gate.resumed()
        delay(300)
        assertEquals(1, mounts.load(), "a resume with everything granted neither checks nor mounts again")
    }

    @Test
    fun installedWithAPermissionMissingShowsTheContentWithTheDialogAndMounts() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()

        gate.reaches { it.step == MiniAppStep.Installed }
        gate.reaches { it.asking }
        delay(300)

        assertFalse(gate.state.value.granted)
        assertEquals(MiniAppStep.Installed, gate.state.value.step)
        assertEquals(1, mounts.load(), "installed runs the hook; it does what the grant allows")
    }

    @Test
    fun setUpSignsInThenChecks() = runBlocking<Unit> {
        val gate = gate()
        gate.reaches { it.step == MiniAppStep.SetUp }

        gate.setUp()

        gate.reaches { it.granted }
        assertEquals(1, signIn.setUps)
        waitFor("mounted") { mounts.load() == 1 }
    }

    @Test
    fun aFailedCheckOffersTryAgainWhichChecksAndMountsAgain() = runBlocking<Unit> {
        answer = Answer.Fails
        signIn(true)
        val gate = gate()

        gate.reaches { it.step == MiniAppStep.Checking && it.checkFailed }
        assertEquals(0, mounts.load())

        answer = Answer.Granted
        val before = checks
        gate.retry()

        gate.reaches { it.granted && !it.checkFailed }
        assertTrue(checks > before)
        waitFor("mounted after the retry") { mounts.load() == 1 }
    }

    @Test
    fun reinstallRunsTheHookAgainOnASignInItSucceededOn() = runBlocking<Unit> {
        answer = Answer.Granted
        signIn(true)
        val gate = gate()
        gate.reaches { it.granted && it.hookRun?.count == 1 }

        gate.reinstall()

        gate.reaches { it.hookRun?.count == 2 }
        assertEquals(2, mounts.load())
    }

    @Test
    fun reinstallWaitsForAGrantThatReadsTheDrive() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate(ownDrive = ownDrive)
        gate.reaches { it.step == MiniAppStep.Installed }
        delay(300)
        val before = mounts.load()

        gate.reinstall()
        delay(300)

        assertEquals(before, mounts.load())
    }

    @Test
    fun aResumeWhileAPermissionIsMissingChecksAgainAndRunsTheHookAgainOnceItLands() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.step == MiniAppStep.Installed }
        gate.reaches { it.asking }
        // Off to the owner console, which grants it.
        gate.openedOwnerConsole()
        answer = Answer.Granted
        val before = checks

        gate.resumed()

        gate.reaches { it.granted }
        assertTrue(checks > before)
        waitFor("once installed, again once granted") { mounts.load() == 2 }
    }

    @Test
    fun aResumeAfterANoChecksAgainWithoutAsking() = runBlocking<Unit> {
        val gate = saidNo()
        val before = checks

        gate.resumed()
        withTimeout(10.seconds) { while (checks == before) delay(20) }
        delay(300)

        assertFalse(asks(gate))
        assertEquals(MiniAppStep.Installed, gate.state.value.step, "the content stays after a no")
    }

    @Test
    fun aResumeWhileTheDialogIsUpChecksAgainAndKeepsIt() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.step == MiniAppStep.Installed }
        gate.reaches { it.asking }
        val before = checks

        gate.resumed()
        withTimeout(10.seconds) { while (checks == before) delay(20) }
        delay(300)
        assertTrue(asks(gate))

        answer = Answer.Granted
        gate.resumed()
        gate.reaches { it.granted }
        assertFalse(gate.state.value.asking, "granted takes the dialog away")
    }

    @Test
    fun aNewSignInAsksAgain() = runBlocking<Unit> {
        val gate = saidNo()

        signIn(true, token = "b")

        gate.reaches { it.asking }
    }

    @Test
    fun setUpAsksAgainAfterANo() = runBlocking<Unit> {
        val gate = saidNo()

        gate.setUp()

        gate.reaches { it.asking }
    }

    @Test
    fun theBannerAsksAgainAfterANo() = runBlocking<Unit> {
        val gate = saidNo()

        gate.askAgain()

        gate.reaches { it.asking }
    }

    @Test
    fun aFailedCheckWhileInstalledOffersTryAgainOverTheContent() = runBlocking<Unit> {
        val gate = saidNo()
        answer = Answer.Fails

        gate.resumed()

        gate.reaches { it.step == MiniAppStep.Installed && it.checkFailure == FailureKind.Server }
        answer = Answer.Granted
        gate.retry()
        gate.reaches { it.granted && !it.checkFailed }
    }

    @Test
    fun aCheckThatCantReachTheServerIsQuietAndChecksAgainOnceConnected() = runBlocking<Unit> {
        val gate = saidNo()
        answer = Answer.Offline

        gate.resumed()

        gate.reaches { it.step == MiniAppStep.Installed && it.checkFailure == FailureKind.Network }
        answer = Answer.Granted
        online.value = true
        gate.reaches { it.granted && !it.checkFailed }
    }

    @Test
    fun aCheckThatCantReachTheServerWhileConnectedWaitsForTheNextResume() = runBlocking<Unit> {
        online.value = true
        val gate = saidNo()
        answer = Answer.Offline

        gate.resumed()
        gate.reaches { it.step == MiniAppStep.Installed && it.checkFailure == FailureKind.Network }
        delay(300)
        assertEquals(1, unreached.load(), "a failed check tried again by itself")

        answer = Answer.Granted
        gate.resumed()
        gate.reaches { it.granted && !it.checkFailed }
    }

    @Test
    fun aConnectionBackChecksNothingAfterACheckThatDidntFail() = runBlocking<Unit> {
        val gate = saidNo()
        val before = checks

        online.value = true
        delay(300)

        assertEquals(before, checks, "a connection back checked again with nothing failed")
    }

    @Test
    fun theHookRunsOneAtATime() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val running = AtomicInt(0)
        val most = AtomicInt(0)
        val gate = gate {
            val now = running.incrementAndFetch()
            if (now > most.load()) most.store(now)
            delay(500)
            running.decrementAndFetch()
            mounts.incrementAndFetch()
        }
        gate.reaches { it.step == MiniAppStep.Installed }
        gate.reaches { it.asking }

        answer = Answer.Granted
        gate.resumed()
        gate.reaches { it.granted }

        waitFor("installed, then granted") { mounts.load() == 2 }
        assertEquals(1, most.load())
    }

    @Test
    fun aShareWaitsForTheWholeGrant() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.step == MiniAppStep.Installed }
        val share = async { gate.granted() }
        delay(300)
        assertFalse(share.isCompleted, "installed is not enough to write")

        answer = Answer.Granted
        gate.resumed()

        withTimeout(10.seconds) { share.await() }
    }

    @Test
    fun aRevokeAfterAQuietGrantIsNoticed() = runBlocking<Unit> {
        val gate = saidNo()
        answer = Answer.Granted
        gate.resumed()
        gate.reaches { it.granted }
        assertFalse(gate.state.value.asking)
        gate.reaches { !it.declined }

        answer = Answer.Missing
        eventBus.emit(BackendEvent.DriveAuthorizationFailed("revoked"))

        gate.reaches { !it.granted }
        gate.reaches { it.asking }
    }

    @Test
    fun aRefusalOfTheAppsOwnSignInChecksAgainAndAnotherAppsDoesNot() = runBlocking<Unit> {
        signIn(true)
        val gate = gate()
        gate.reaches { it.granted }
        val before = checks

        answer = Answer.Missing
        eventBus.emit(BackendEvent.PermissionRefused("another-apps-token"))
        delay(500)
        assertEquals(before, checks)

        eventBus.emit(BackendEvent.PermissionRefused("app-token"))
        gate.reaches { it.asking }
    }

    @Test
    fun theScreenOffersTheDialogAgainOnlyWhileANoStandsAndAPermissionIsMissing() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.step == MiniAppStep.Installed }
        assertFalse(gate.state.value.asksAgain, "the dialog asks itself")
        gate.decline()
        gate.reaches { it.asksAgain }

        gate.askAgain()

        gate.reaches { it.asking }
        gate.reaches { !it.asksAgain }
    }

    @Test
    fun aNoInTheOwnerConsoleKeepsACheckStillOutFromAsking() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.asking }
        gate.openedOwnerConsole()
        slow = 500
        val before = checks

        gate.retry()
        delay(100)
        eventBus.emit(BackendEvent.PermissionsExtensionCanceled(requester = "test"))
        withTimeout(10.seconds) { while (checks == before) delay(20) }
        delay(800)

        assertFalse(asks(gate), "the check that was out came back after the no")
        assertTrue(gate.state.value.declined)
    }

    @Test
    fun nothingIsAskedBeforeTheScreenOpens() = runBlocking<Unit> {
        signIn(true)
        val gate = gate(opened = false)
        delay(300)

        assertEquals(0, checks, "a gate held from sign-in checked before its screen opened")
        assertEquals(MiniAppStep.Checking, gate.state.value.step)

        gate.start()
        gate.reaches { it.granted }
        waitFor("mounted on open") { mounts.load() == 1 }
    }

    @Test
    fun theScreenOpenedLastShowsTheDialog() = runBlocking<Unit> {
        val gate = gate()
        val first = Any()
        val second = Any()

        gate.hosted(first)
        gate.hosted(second)
        withTimeout(10.seconds) { gate.dialogHost.first { it === second } }

        gate.left(second)
        withTimeout(10.seconds) { gate.dialogHost.first { it === first } }
    }

    private val ownDrive = TargetDrive(Uuid.parseHex(driveAlias), Uuid.parseHex(driveType))

    @Test
    fun theOwnDriveWaitsUntilTheGrantReadsIt() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate(ownDrive)
        gate.reaches { it.step == MiniAppStep.Installed }
        delay(300)
        assertEquals(0, mounts.load(), "mounting a drive the grant can't read 403s on every device")
        assertEquals(null, gate.state.value.hookRun, "a screen's own part ran on a grant that can't read the drive")

        answer = Answer.DriveOnly
        gate.resumed()

        waitFor("mounted once the grant reads the drive, another permission still missing") { mounts.load() == 1 }
        assertFalse(gate.state.value.granted)
    }

    @Test
    fun aFailedMountOffersTryAgain() = runBlocking<Unit> {
        signIn(true)
        var fails = true
        val gate = gate(ownDrive) {
            if (fails) error("mount failed")
            mounts.incrementAndFetch()
        }
        gate.reaches { it.step == MiniAppStep.Installed && it.checkFailed }

        fails = false
        gate.retry()

        gate.reaches { !it.checkFailed }
        waitFor("mounted on Try again") { mounts.load() == 1 }
    }

    @Test
    fun aSignInAgainKeepsTheContentAndWaitsForItsOwnCheck() = runBlocking<Unit> {
        signIn(true)
        val gate = gate()
        gate.reaches { it.granted }
        val steps = java.util.concurrent.CopyOnWriteArrayList<MiniAppStep>()
        val watching = launch(Dispatchers.Default) { gate.state.collect { steps += it.step } }
        delay(100)
        answer = Answer.Missing

        signIn(true, token = "b")

        gate.reaches { !it.granted }
        val share = async { gate.granted() }
        delay(300)
        watching.cancel()
        assertFalse(share.isCompleted, "the last sign-in's grant isn't this one's")
        share.cancel()
        assertTrue(steps.all { it == MiniAppStep.Installed }, "the content stayed: $steps")
    }

    private suspend fun saidNo(): MiniAppGate {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.step == MiniAppStep.Installed }
        gate.reaches { it.asking }
        gate.decline()
        gate.reaches { it.declined }
        return gate
    }

    @Test
    fun theGateRunsOnMain() = runBlocking<Unit> {
        signIn(true)
        val hookOn = java.util.concurrent.CopyOnWriteArrayList<String>()
        val gate = gate { hookOn += Thread.currentThread().name }

        gate.reaches { it.granted }
        waitFor("the hook ran") { hookOn.isNotEmpty() }

        assertEquals(setOf(MAIN), hookOn.map { it.substringBefore(" @") }.toSet())
        assertEquals(setOf(MAIN), signIn.withdrawnOn.map { it.substringBefore(" @") }.toSet())
    }

    @Test
    fun theHookRunIsTheSignInsOwn() = runBlocking<Unit> {
        signIn(true)
        val gate = gate()
        gate.reaches { it.hookRun?.token == "a" }

        signIn(false)
        gate.reaches { it.step == MiniAppStep.SetUp && it.hookRun == null }

        signIn(true, token = "b")
        gate.reaches { it.hookRun?.token == "b" }
    }

    @Test
    fun aFailedHookGoesWithItsSignInAndTryAgainWaitsForTheDrive() = runBlocking<Unit> {
        signIn(true)
        var fails = true
        val gate = gate(ownDrive) {
            if (fails) error("mount failed")
            mounts.incrementAndFetch()
        }
        gate.reaches { it.checkFailed }
        fails = false
        answer = Answer.Missing

        signIn(true, token = "b")
        gate.reaches { it.step == MiniAppStep.Installed && !it.checkFailed }
        gate.retry()
        delay(300)

        assertEquals(0, mounts.load(), "Try again mounted a drive the new sign-in's grant can't read")
    }

    @Test
    fun aReturnWithoutAnAnswerAsksAgain() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.asking }

        gate.openedOwnerConsole()
        assertFalse(gate.state.value.asksAgain, "no banner while the user is in the owner console")
        gate.reaches { !it.asking && it.away }
        assertFalse(gate.state.value.asksAgain, "no banner while the user is in the owner console")
        gate.resumed()

        gate.reaches { it.asking }
    }

    @Test
    fun aGrantGivenInTheOwnerConsoleDoesNotBringTheDialogBack() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.asking }
        gate.openedOwnerConsole()
        gate.reaches { !it.asking }
        val asked = java.util.concurrent.atomic.AtomicBoolean(false)
        val watching = launch(Dispatchers.Default) { gate.state.collect { if (it.asking) asked.set(true) } }
        answer = Answer.Granted
        slow = 300

        gate.resumed()
        gate.reaches { it.granted && !it.away }
        watching.cancel()

        assertFalse(asked.get(), "the dialog came back before the fresh verdict")
    }

    @Test
    fun aNoSuppressesTheDialogAndTheBannerAsksAgain() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.asking }

        gate.decline()
        gate.reaches { !it.asking && it.asksAgain }
        gate.askAgain()

        gate.reaches { it.asking }
    }

    @Test
    fun anOlderCheckCantUndoANewerVerdict() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.asking }
        slow = 500
        gate.retry()
        delay(100)
        answer = Answer.Granted
        slow = 0

        gate.retry()
        gate.reaches { it.granted }
        delay(800)

        assertTrue(gate.state.value.granted, "the check started before the grant undid it")
    }

    @Test
    fun aLateFailureCantUndoANewerVerdict() = runBlocking<Unit> {
        signIn(true)
        val gate = gate()
        gate.reaches { it.granted }
        answer = Answer.Fails
        slow = 500
        gate.retry()
        delay(100)
        answer = Answer.Granted
        slow = 0

        gate.retry()
        delay(800)

        assertFalse(gate.state.value.checkFailed, "an older check's failure showed over a newer verdict")
        assertTrue(gate.state.value.granted)
    }

    @Test
    fun aVerdictFinishingFirstStandsWhileANewerCheckIsOut() = runBlocking<Unit> {
        signIn(true)
        val gate = gate()
        gate.reaches { it.granted }
        answer = Answer.Missing
        gate.retry()
        gate.reaches { it.missing }
        slow = 500
        answer = Answer.Granted

        gate.retry()
        delay(100)
        assertTrue(gate.state.value.missing, "a check still out took the verdict away")
        gate.reaches { it.granted }
    }

    @Test
    fun tryAgainKeepsANo() = runBlocking<Unit> {
        val gate = saidNo()

        gate.retry()
        delay(500)

        assertFalse(gate.state.value.asking, "Try again on a failed check brought a declined dialog back")
        assertTrue(gate.state.value.declined)
    }

    @Test
    fun tryAgainWhileInTheOwnerConsoleDoesNotAsk() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.asking }
        gate.openedOwnerConsole()

        gate.retry()
        delay(500)

        assertFalse(gate.state.value.asking)
        assertTrue(gate.state.value.away)
    }

    @Test
    fun aVerdictOnAnOlderSignInIsDropped() = runBlocking<Unit> {
        slow = 500
        signIn(true)
        val gate = gate()
        delay(100)

        signInWith("another-token")
        delay(800)

        assertEquals(MiniAppStep.Checking, gate.state.value.step, "the old token's grant answered for the new one")
        assertFalse(gate.state.value.granted)
    }

    @Test
    fun aFailedHookOnAnOlderSignInIsNotTheNewOnes() = runBlocking<Unit> {
        signIn(true)
        val started = java.util.concurrent.atomic.AtomicBoolean(false)
        val gate = gate(ownDrive) {
            started.set(true)
            delay(500)
            error("mount failed")
        }
        waitFor("the hook started") { started.get() }
        answer = Answer.Missing

        signIn(true, token = "b")
        gate.reaches { it.step == MiniAppStep.Installed && it.missing }
        delay(800)

        assertFalse(gate.state.value.checkFailed, "the old sign-in's failed hook showed on the new one")
    }

    @Test
    fun anOlderFailureBeforeANewerVerdictNeverShows() = runBlocking<Unit> {
        signIn(true)
        val gate = gate()
        gate.reaches { it.granted }
        answer = Answer.Fails
        slow = 100
        gate.retry()
        delay(20)
        answer = Answer.Granted
        slow = 500

        val failures = mutableListOf<Boolean>()
        val watch = launch(Dispatchers.Default) { gate.state.collect { failures += it.checkFailed } }
        gate.retry()
        delay(800)
        watch.cancel()

        assertFalse(true in failures, "the older check's failure showed")
        assertTrue(gate.state.value.granted)
    }

    @Test
    fun theGateRunsOnlyWhileAScreenIsOpen() = runBlocking<Unit> {
        signIn(true)
        val gate = gate(opened = false)
        val screen = Any()
        gate.hosted(screen)
        gate.start()
        gate.reaches { it.granted }
        waitFor("mounted on open") { mounts.load() == 1 }

        gate.left(screen)
        val checked = checks
        signInWith("b-token")
        signIn(true, token = "b")
        eventBus.emit(BackendEvent.DriveAuthorizationFailed("revoked"))
        delay(500)
        assertEquals(checked, checks, "a gate with no screen checked")
        assertEquals(1, mounts.load(), "a gate with no screen ran its hook")

        gate.hosted(Any())
        gate.start()
        waitFor("checked again on return") { checks > checked }
        waitFor("the new sign-in's hook on return") { mounts.load() == 2 }
    }

    @Test
    fun aHookStartedBeforeTheLastScreenLeftFinishesAndIsNotRunAgainOnTheNextOpen() = runBlocking<Unit> {
        signIn(true)
        val hooks = AtomicInt(0)
        val gate = gate(opened = false) {
            hooks.incrementAndFetch()
            delay(500)
            mounts.incrementAndFetch()
        }
        val screen = Any()
        gate.hosted(screen)
        gate.start()
        waitFor("the hook started") { hooks.load() == 1 }

        gate.left(screen)
        waitFor("the hook finished with no screen") { mounts.load() == 1 }

        gate.reaches { it.hookRun != null }
        gate.hosted(Any())
        gate.start()
        delay(500)
        assertEquals(1, mounts.load(), "the hook ran again on the same sign-in")
    }

    @Test
    fun aRunQueuedForTheGrantRunsAfterTheLastScreenLeft() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val hooks = AtomicInt(0)
        val gate = gate(opened = false) {
            hooks.incrementAndFetch()
            delay(500)
            mounts.incrementAndFetch()
        }
        val screen = Any()
        gate.hosted(screen)
        gate.start()
        waitFor("the first run started") { hooks.load() == 1 }
        answer = Answer.Granted
        gate.retry()
        gate.reaches { it.granted }

        gate.left(screen)

        waitFor("the grant's run ran") { mounts.load() == 2 }
        gate.reaches { it.hookRun?.count == 2 }
    }

    @Test
    fun aScreenOpeningAgainOnTheSameSignInShowsWhatTheLastOneHad() = runBlocking<Unit> {
        signIn(true)
        val gate = gate(opened = false)
        val screen = Any()
        gate.hosted(screen)
        gate.start()
        gate.reaches { it.granted && it.hookRun != null }
        val checked = checks
        gate.left(screen)

        val steps = java.util.concurrent.CopyOnWriteArrayList<MiniAppStep>()
        val watching = scope.launch { gate.state.collect { steps += it.step } }
        gate.hosted(Any())
        gate.start()
        waitFor("checked again quietly") { checks > checked }
        delay(300)
        watching.cancel()

        assertEquals(listOf(MiniAppStep.Installed), steps.distinct(), "the spinner showed on the same sign-in")
        assertEquals(1, mounts.load(), "the hook ran again on the same sign-in")
    }

    @Test
    fun aSlowReturnDoesNotEndANewerVisitToTheOwnerConsole() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.asking }
        gate.openedOwnerConsole()
        slow = 500
        gate.resumed()
        delay(100)

        gate.openedOwnerConsole()
        delay(800)

        assertTrue(gate.state.value.away, "the earlier return ended the newer visit")
        assertFalse(gate.state.value.asking)
    }

    @Test
    fun offlineAnAppOnThisDeviceOpensUnderTheFailedCheck() = runBlocking<Unit> {
        answer = Answer.Fails
        signIn(true)
        val gate = gate(onDevice = { true })

        gate.reaches { it.step == MiniAppStep.Installed && it.checkFailed }
        assertFalse(gate.state.value.granted)
        assertEquals(0, mounts.load(), "a hook ran on a check that failed")

        answer = Answer.Granted
        gate.retry()
        gate.reaches { it.granted && !it.checkFailed }
        waitFor("mounted once the check came back") { mounts.load() == 1 }
    }

    @Test
    fun anAppOnThisDeviceOpensWhileItsCheckRunsAndMovesToSetUpWhenItsSignInGoes() = runBlocking<Unit> {
        slow = 3_000
        signIn(true)
        val gate = gate(onDevice = { true })

        gate.reaches { it.step == MiniAppStep.Installed }
        assertFalse(gate.state.value.checkFailed)
        assertEquals(0, mounts.load(), "a hook ran before the check")

        signIn(false)
        gate.reaches { it.step == MiniAppStep.SetUp }
    }

    @Test
    fun offlineAnAppNotOnThisDeviceOffersTryAgain() = runBlocking<Unit> {
        answer = Answer.Fails
        signIn(true)
        val gate = gate()

        gate.reaches { it.checkFailed }
        delay(200)
        assertEquals(MiniAppStep.Checking, gate.state.value.step)
    }

    @Test
    fun aScreenOpeningOnAnotherSignInStartsFromChecking() = runBlocking<Unit> {
        signIn(true)
        val gate = gate(opened = false)
        val screen = Any()
        gate.hosted(screen)
        gate.start()
        gate.reaches { it.granted && it.hookRun != null }

        gate.left(screen)
        signInWith("b-token")
        signIn(true, token = "b")
        gate.hosted(Any())

        gate.reaches { it.step == MiniAppStep.Checking }
        assertFalse(gate.state.value.granted)
        assertEquals(null, gate.state.value.hookRun)
        gate.start()
        gate.reaches { it.hookRun?.token == "b" }
    }

    @Test
    fun aDriveDeniedWhileTheGrantStillReadsItIsMountedAgain() = runBlocking<Unit> {
        val denied = MutableStateFlow(false)
        signIn(true)
        gate(ownDrive = ownDrive, mounted = { !denied.value }, denied = denied)
        waitFor("installed") { mounts.load() == 1 }

        denied.value = true

        waitFor("mounted again") { mounts.load() == 2 }
    }

    @Test
    fun aDriveTheServerKeepsDenyingIsMountedAgainOncePerVerdict() = runBlocking<Unit> {
        val denied = MutableSharedFlow<Boolean>(replay = 1)
        var mountedNow = true
        signIn(true)
        val gate = gate(ownDrive = ownDrive, mounted = { mountedNow }, denied = denied)
        val screen = Any()
        gate.hosted(screen)
        waitFor("installed") { mounts.load() == 1 }

        mountedNow = false
        denied.emit(true)
        waitFor("mounted again") { mounts.load() == 2 }
        denied.emit(true)
        denied.emit(false)
        delay(100)
        denied.emit(true)
        delay(300)
        assertEquals(2, mounts.load(), "the same verdict mounts again once")

        gate.left(screen)
        gate.hosted(Any())
        gate.start()
        waitFor("a new verdict mounts again") { mounts.load() == 3 }
    }

    @Test
    fun aRecheckAskingTheSameIsNotANewVerdictForADeniedDrive() = runBlocking<Unit> {
        answer = Answer.DriveOnly
        val denied = MutableSharedFlow<Boolean>(replay = 1)
        var mountedNow = true
        signIn(true)
        gate(ownDrive = ownDrive, mounted = { mountedNow }, denied = denied)
        waitFor("installed") { mounts.load() == 1 }

        mountedNow = false
        denied.emit(true)
        waitFor("mounted again") { mounts.load() == 2 }
        val checked = checks
        eventBus.emit(BackendEvent.DriveAuthorizationFailed("denied again"))
        waitFor("checked again") { checks > checked }
        delay(100)
        denied.emit(false)
        delay(100)
        denied.emit(true)
        delay(300)

        assertEquals(2, mounts.load(), "a check that asks the same mounted again")
    }

    @Test
    fun aShareIntoTheAppWaitsOnlyForItsOwnDrive() = runBlocking<Unit> {
        answer = Answer.DriveOnly
        signIn(true)
        val gate = gate(ownDrive = ownDrive)
        gate.reaches { it.missing }

        withTimeout(10.seconds) { gate.ownDriveGranted() }
    }

    @Test
    fun aShareWaitsWhileTheGrantLacksTheOwnDrive() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate(ownDrive = ownDrive)
        gate.reaches { it.missing }
        val share = async { gate.ownDriveGranted() }
        delay(300)
        assertFalse(share.isCompleted, "it can't write the drive yet")

        answer = Answer.Granted
        gate.resumed()

        withTimeout(10.seconds) { share.await() }
    }

    @Test
    fun aDriveLostWhileNoScreenWasOpenIsMountedAgainOnTheNextOne() = runBlocking<Unit> {
        var mountedNow = true
        signIn(true)
        val gate = gate(ownDrive = ownDrive, mounted = { mountedNow })
        val screen = Any()
        gate.hosted(screen)
        waitFor("installed") { mounts.load() == 1 }
        gate.left(screen)

        mountedNow = false
        gate.hosted(Any())
        gate.start()

        waitFor("mounted again") { mounts.load() == 2 }
    }

    @Test
    fun aRunQueuedWhileTheGrantLostTheDriveInstallsNothing() = runBlocking<Unit> {
        val denied = MutableStateFlow(false)
        val release = CompletableDeferred<Unit>()
        signIn(true)
        val gate = gate(ownDrive = ownDrive, mounted = { !denied.value }, denied = denied) {
            if (mounts.incrementAndFetch() == 1) release.await()
        }
        waitFor("the first run started") { mounts.load() == 1 }
        // A 403 queues a second run behind the first; the grant then stops reading the drive.
        denied.value = true
        answer = Answer.Missing
        gate.retry()
        gate.reaches { it.missing }

        release.complete(Unit)
        gate.reaches { it.hookRun != null }
        delay(300)

        assertEquals(1, mounts.load(), "the queued run mounted on a grant that can't read the drive")
        assertEquals(1, gate.state.value.hookRun?.count, "the queued run counted as an install")
    }

    private val noBrowser = object : MiniAppBrowser {
        override val blockedUrl: String? = null
        override fun open(url: String) = Unit
    }

    @Composable
    private fun AppOnNavHost(gate: MiniAppGate, activity: ViewModelStoreOwner, start: String, named: Boolean = true, onNav: (NavHostController) -> Unit) {
        CompositionLocalProvider(LocalViewModelStoreOwner provides activity) {
            val nav = rememberNavController()
            onNav(nav)
            // Unnamed, a screen counts once it's drawn.
            MiniAppScreens(nav, gateOf = { entry -> gate.takeIf { named && entry.destination.route in setOf("app", "app2") } }) {
                NavHost(nav, startDestination = start) {
                    composable("app") { MiniAppGateHost(gate, MR.string.mini_app_try_again, noBrowser, setUp = {}) {} }
                    composable("app2") { MiniAppGateHost(gate, MR.string.mini_app_try_again, noBrowser, setUp = {}) {} }
                    composable("other") {}
                }
            }
        }
    }

    private fun activity() = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    private fun NavHostController.switchTab(to: String, from: String) = navigate(to) {
        popUpTo(from) { inclusive = true; saveState = true }
        restoreState = true
    }

    // Opened and not closed since: the gate runs for a screen on the back stack.
    private val inUse get() = signIn.used.load() - signIn.closed.load()

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aTabSwitchLeavesTheScreenAndComingBackOpensIt() {
        // The navigation's lifecycles are the compose test's to drive, on its own Main.
        Dispatchers.resetMain()
        val gate = runBlocking { gate(opened = false) }
        lateinit var nav: NavHostController
        runComposeUiTest {
            setContent { AppOnNavHost(gate, activity(), start = "app", named = false) { nav = it } }
            waitForIdle()
            assertEquals(1, inUse)

            runOnIdle { nav.switchTab("other", from = "app") }
            waitForIdle()
            assertEquals(0, inUse)

            runOnIdle { nav.switchTab("app", from = "other") }
            waitForIdle()
            assertEquals(1, inUse)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aFastSwitchAwayAndBackKeepsTheGateRunning() {
        Dispatchers.resetMain()
        val gate = runBlocking { gate(opened = false) }
        lateinit var nav: NavHostController
        runComposeUiTest {
            setContent { AppOnNavHost(gate, activity(), start = "app") { nav = it } }
            waitForIdle()

            runOnIdle {
                nav.switchTab("other", from = "app")
                nav.switchTab("app", from = "other")
            }
            waitForIdle()

            assertEquals(1, inUse)
            assertNotNull(gate.dialogHost.value)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aScreenSwappedForAnotherOfTheSameAppKeepsTheGateRunning() {
        Dispatchers.resetMain()
        val gate = runBlocking { gate(opened = false) }
        lateinit var nav: NavHostController
        runComposeUiTest {
            setContent { AppOnNavHost(gate, activity(), start = "other") { nav = it } }
            runOnIdle { nav.navigate("app") }
            waitForIdle()
            assertEquals(1, inUse)

            runOnIdle { nav.switchTab("app2", from = "app") }
            waitForIdle()

            assertEquals(0, signIn.closed.load(), "the gate didn't stop")
            assertEquals(1, inUse)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aPoppedScreenLeaves() {
        Dispatchers.resetMain()
        val gate = runBlocking { gate(opened = false) }
        lateinit var nav: NavHostController
        runComposeUiTest {
            setContent { AppOnNavHost(gate, activity(), start = "other") { nav = it } }
            runOnIdle { nav.navigate("app") }
            waitForIdle()
            assertEquals(1, inUse)

            runOnIdle { nav.popBackStack() }
            waitForIdle()
            assertEquals(0, inUse)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aRotationKeepsTheScreenAndATabSwitchAfterLeavesIt() {
        Dispatchers.resetMain()
        val gate = runBlocking { gate(opened = false) }
        val activity = activity()
        var saved = SaveableStateRegistry(null) { true }
        var shown by mutableStateOf(true)
        lateinit var nav: NavHostController
        runComposeUiTest {
            setContent {
                if (shown) CompositionLocalProvider(LocalSaveableStateRegistry provides saved) {
                    AppOnNavHost(gate, activity, start = "app") { nav = it }
                }
            }
            waitForIdle()

            // A rotation: the activity saves, its composition goes, and a new one restores what it saved.
            val state = runOnIdle { saved.performSave() }
            shown = false
            waitForIdle()
            saved = SaveableStateRegistry(state) { true }
            shown = true
            waitForIdle()
            assertEquals(1, signIn.used.load())
            assertEquals(0, signIn.closed.load())

            runOnIdle { nav.switchTab("other", from = "app") }
            waitForIdle()
            assertEquals(1, signIn.closed.load())
        }
    }

    @Test
    fun aHookWaitingOnAnotherSignInLetsTheNextOneRun() = runBlocking<Unit> {
        signIn(true, token = "a")
        val gate = gate {
            if (signIn.token.value == "a") awaitCancellation()
            mounts.incrementAndFetch()
        }
        waitFor("a's hook started") { signIn.token.value == "a" && gate.state.value.installed == true }
        delay(200)

        signIn(true, token = "b")

        gate.reaches { it.hookRun?.token == "b" }
        assertEquals(1, mounts.load())
    }

    @Test
    fun aDeviceThatCantSayIsNotOnIt() = runBlocking<Unit> {
        answer = Answer.Fails
        signIn(true)
        val gate = gate(onDevice = { error("registry unreadable") })

        gate.reaches { it.checkFailed }
        delay(200)
        assertEquals(MiniAppStep.Checking, gate.state.value.step)

        answer = Answer.Granted
        gate.retry()
        gate.reaches { it.granted }
    }

    @Test
    fun anOwnerConsoleThatDidNotOpenAsksAgain() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.asking }
        gate.openedOwnerConsole()
        assertFalse(gate.state.value.asking)

        gate.ownerConsoleDidNotOpen()

        gate.reaches { it.asking && !it.away }
    }

    @Test
    fun theLastScreenLeavingDropsAPendingSetUp() = runBlocking<Unit> {
        val gate = gate()
        val first = Any()
        val second = Any()
        gate.hosted(first)
        gate.hosted(second)

        gate.left(first)
        assertEquals(0, signIn.closed.load())
        gate.left(second)
        assertEquals(1, signIn.closed.load())
        gate.start()
        assertEquals(2, signIn.used.load(), "one use per run, each closed when its last screen goes")
    }

    @Test
    fun aFailedSignInAgainIsTheGatesToShow() = runBlocking<Unit> {
        signIn(true)
        val gate = gate()
        gate.reaches { it.granted }

        signIn.failed.value = true

        gate.reaches { it.signInFailed }
    }

    @Test
    fun eachScreenOpeningReadsAnUnreadSignInAgain() = runBlocking<Unit> {
        val gate = gate()
        gate.start()

        assertEquals(2, signIn.opened.load())
        assertEquals(1, signIn.used.load())
    }

    private fun asks(gate: MiniAppGate) = gate.state.value.asking

    @Test
    fun aSignOutShowsTheSetUpAndForgetsTheGrant() = runBlocking<Unit> {
        signIn(true)
        val gate = gate()
        gate.reaches { it.granted }
        answer = Answer.Missing

        signIn(false)
        gate.reaches { it.step == MiniAppStep.SetUp && !it.granted }

        signIn(true)
        gate.reaches { it.step == MiniAppStep.Installed }
        delay(300)
        assertFalse(gate.state.value.granted, "the new sign-in is checked, not opened on the old grant")
        waitFor("each new install runs the hook") { mounts.load() == 2 }
    }

    @Test
    fun aSignOutTakesTheDialogAwayWithTheContent() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.asking }

        signIn(false)

        gate.reaches { it.step == MiniAppStep.SetUp }
        assertFalse(gate.state.value.asking, "the old sign-in's dialog over the set-up")
    }

    private companion object {
        const val MAIN = "test-main"
    }
}
