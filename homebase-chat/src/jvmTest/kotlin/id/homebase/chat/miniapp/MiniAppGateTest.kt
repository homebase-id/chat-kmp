package id.homebase.chat.miniapp

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.youauth.AppPermissionType
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.PermissionExtensionConfig
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.api.youauth.TargetDriveAccessRequest
import id.homebase.chat.conversationlist.ExtendPermissionUiState
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import androidx.lifecycle.viewModelScope
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.delay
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
    private enum class Answer { Granted, Missing, Fails, DriveOnly }

    @Volatile private var slow = 0L

    private val engine = MockEngine {
        delay(slow)
        if (answer == Answer.Fails) return@MockEngine respondError(HttpStatusCode.ServiceUnavailable)
        val grants = if (answer == Answer.Missing) "" else grant
        val keys = if (answer == Answer.Granted) "${AppPermissionType.ReadConnections.value}" else ""
        val body = """{ "caller": { "odinId": "me.example.com", "securityLevel": "app" }, "permissionContext": { "permissionGroups": [ { "driveGrants": [ $grants ], "permissionSet": { "keys": [ $keys ] } } ] } }"""
        respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    }
    private val checks get() = engine.requestHistory.size

    private val signIn = object : MiniAppSignIn {
        override val needsSetUp = MutableStateFlow(true)
        override val token = MutableStateFlow<String?>(null)
        var setUps = 0
        val opened = AtomicInt(0)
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
    private val checkers = java.util.concurrent.CopyOnWriteArrayList<ExtendPermissionViewModel>()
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
            checkers.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() }
        }
        Dispatchers.resetMain()
        main.close()
    }

    private suspend fun gate(ownDrive: TargetDrive? = null, opened: Boolean = true, onInstalled: suspend () -> Unit = { mounts.incrementAndFetch() }): MiniAppGate {
        val credentials = CredentialsManager()
        credentials.setActiveCredentials(ApiCredentials.create(OdinId("me.example.com"), "app-token", SecureByteArray(ByteArray(16) { 1 })))
        val permissions = ExtendPermissionViewModel(
            securityContextProvider = SecurityContextProvider(HttpClient(engine), credentials),
            credentialsManager = credentials,
            eventBus = eventBus,
            config = config,
            autoCheck = false,
        ).also { checkers += it }
        return MiniAppGate(permissions, signIn, scope, ownDrive, onNotInstalled = { notInstalled.incrementAndFetch() }, onInstalled = onInstalled)
            .also { if (opened) it.start() }
    }

    private suspend fun MiniAppGate.reaches(check: (MiniAppGateState) -> Boolean) = withTimeout(10.seconds) { state.first(check) }

    private suspend fun waitFor(what: String, condition: () -> Boolean) = withTimeout(10.seconds) {
        while (!condition()) delay(20)
        assertTrue(condition(), what)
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
        assertEquals(ExtendPermissionUiState.Idle, gate.permissions.uiState.value)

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
        withTimeout(10.seconds) { gate.permissions.uiState.first { it is ExtendPermissionUiState.ShowDialog } }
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
    fun aResumeWhileAPermissionIsMissingChecksAgainAndRunsTheHookAgainOnceItLands() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.step == MiniAppStep.Installed }
        withTimeout(10.seconds) { gate.permissions.uiState.first { it is ExtendPermissionUiState.ShowDialog } }
        // Off to the owner console, which grants it.
        gate.permissions.dismissDialog()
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
        withTimeout(10.seconds) { gate.permissions.uiState.first { it is ExtendPermissionUiState.ShowDialog } }
        val before = checks

        gate.resumed()
        withTimeout(10.seconds) { while (checks == before) delay(20) }
        delay(300)
        assertTrue(asks(gate))

        answer = Answer.Granted
        gate.resumed()
        gate.reaches { it.granted }
        assertEquals(ExtendPermissionUiState.Idle, gate.permissions.uiState.value, "granted takes the dialog away")
    }

    @Test
    fun aNewSignInAsksAgain() = runBlocking<Unit> {
        val gate = saidNo()

        signIn(true, token = "b")

        withTimeout(10.seconds) { gate.permissions.uiState.first { it is ExtendPermissionUiState.ShowDialog } }
    }

    @Test
    fun setUpAsksAgainAfterANo() = runBlocking<Unit> {
        val gate = saidNo()

        gate.setUp()

        withTimeout(10.seconds) { gate.permissions.uiState.first { it is ExtendPermissionUiState.ShowDialog } }
    }

    @Test
    fun tryAgainAsksAgainAfterANo() = runBlocking<Unit> {
        val gate = saidNo()

        gate.retry()

        withTimeout(10.seconds) { gate.permissions.uiState.first { it is ExtendPermissionUiState.ShowDialog } }
    }

    @Test
    fun aFailedCheckWhileInstalledOffersTryAgainOverTheContent() = runBlocking<Unit> {
        val gate = saidNo()
        answer = Answer.Fails

        gate.resumed()

        gate.reaches { it.step == MiniAppStep.Installed && it.checkFailed }
        answer = Answer.Granted
        gate.retry()
        gate.reaches { it.granted && !it.checkFailed }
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
        withTimeout(10.seconds) { gate.permissions.uiState.first { it is ExtendPermissionUiState.ShowDialog } }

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
        assertEquals(ExtendPermissionUiState.Idle, gate.permissions.uiState.value)
        gate.reaches { !it.declined }

        answer = Answer.Missing
        eventBus.emit(BackendEvent.DriveAuthorizationFailed("revoked"))

        gate.reaches { !it.granted }
        withTimeout(10.seconds) { gate.permissions.uiState.first { it is ExtendPermissionUiState.ShowDialog } }
    }

    @Test
    fun theScreenOffersTheDialogAgainOnlyWhileANoStandsAndAPermissionIsMissing() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.step == MiniAppStep.Installed }
        assertFalse(gate.state.value.asksAgain, "the dialog asks itself")
        gate.permissions.cancelDialog()
        gate.reaches { it.asksAgain }

        gate.retry()

        withTimeout(10.seconds) { gate.permissions.uiState.first { it is ExtendPermissionUiState.ShowDialog } }
        gate.reaches { !it.asksAgain }
    }

    @Test
    fun aNoInTheOwnerConsoleKeepsACheckStillOutFromAsking() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        withTimeout(10.seconds) { gate.permissions.uiState.first { it is ExtendPermissionUiState.ShowDialog } }
        gate.permissions.dismissDialog()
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
        withTimeout(10.seconds) { gate.permissions.uiState.first { it is ExtendPermissionUiState.ShowDialog } }
        gate.permissions.cancelDialog()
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
    fun aResumeWithoutAnAnswerDoesNotAsk() = runBlocking<Unit> {
        answer = Answer.Missing
        signIn(true)
        val gate = gate()
        gate.reaches { it.step == MiniAppStep.Installed }
        withTimeout(10.seconds) { gate.permissions.uiState.first { it is ExtendPermissionUiState.ShowDialog } }
        // Off to the owner console, back without answering.
        gate.permissions.dismissDialog()
        val before = checks

        gate.resumed()
        withTimeout(10.seconds) { while (checks == before) delay(20) }
        delay(300)

        assertFalse(asks(gate))
    }

    @Test
    fun eachScreenOpeningReadsAnUnreadSignInAgain() = runBlocking<Unit> {
        val gate = gate()
        gate.start()

        assertEquals(2, signIn.opened.load())
    }

    private fun asks(gate: MiniAppGate) = gate.permissions.uiState.value is ExtendPermissionUiState.ShowDialog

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
        withTimeout(10.seconds) { gate.permissions.uiState.first { it is ExtendPermissionUiState.ShowDialog } }

        signIn(false)

        gate.reaches { it.step == MiniAppStep.SetUp }
        assertFalse(gate.permissions.uiState.value is ExtendPermissionUiState.ShowDialog, "the old sign-in's dialog over the set-up")
    }

    private companion object {
        const val MAIN = "test-main"
    }
}
