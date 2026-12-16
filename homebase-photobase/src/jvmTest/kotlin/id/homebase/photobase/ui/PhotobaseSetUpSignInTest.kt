package id.homebase.photobase.ui

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.api.client.drives.TargetDrive
import id.homebase.chat.miniapp.MiniAppDrive
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.chat.miniapp.MiniAppSignIn
import id.homebase.core.config.getPhotobasePermissionExtensionConfig
import id.homebase.core.photobase.PhotobaseProtocol
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import id.homebase.photobase.backup.PhotoBackupController
import id.homebase.photobase.backup.RecordingTriggers
import id.homebase.photobase.backup.backupController
import id.homebase.photobase.backup.testDatabase
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

// Photos checks its grant on its own sign-in: without one it shows onboarding, asking nothing.
class PhotobaseSetUpSignInTest {
    private val photosGrant = """
        { "permissionedDrive": { "drive": { "alias": "${PhotobaseProtocol.DriveAlias.toHexString()}", "type": "${PhotobaseProtocol.DriveType.toHexString()}" }, "permission": "readwrite" } }
    """.trimIndent()
    private var granted = true
    private val engine = MockEngine {
        val grants = if (granted) photosGrant else ""
        val context = """{ "caller": { "odinId": "frodo.example.com", "securityLevel": "app" }, "permissionContext": { "permissionGroups": [ { "driveGrants": [ $grants ] } ] } }"""
        respond(context, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    }
    private val needsSetUp = MutableStateFlow(true)
    private val token = MutableStateFlow<String?>(null)
    private var notInstalled = 0
    private var setUps = 0
    private var withdrawn = 0
    @Volatile private var mounts = 0

    // Photos' Set up signs it in at once and carries on with the press.
    private val signIn = object : MiniAppSignIn {
        override val needsSetUp = this@PhotobaseSetUpSignInTest.needsSetUp
        override val token = this@PhotobaseSetUpSignInTest.token
        override fun press(action: suspend () -> Unit) {
            if (needsSetUp.value) {
                setUps++
                signIn(true)
            }
            runBlocking { action() }
        }
        override fun withdraw() {
            withdrawn++
        }
        override val failed = MutableStateFlow(false)
        override fun signInAgain() = Unit
    }

    private val credentials = CredentialsManager()
    private var signIns = 0

    // As Photos' session does: each sign-in its own token, and a sign-out takes the credentials with it.
    private fun signIn(signed: Boolean) {
        runBlocking {
            if (signed) {
                credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.example.com"), "photos-token-${++signIns}", SecureByteArray(ByteArray(16) { 1 })))
            } else {
                credentials.removeAllCredentials()
            }
        }
        token.value = "photos-token-$signIns".takeIf { signed }
        needsSetUp.value = !signed
    }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(Dispatchers.Default)

    @AfterTest
    fun tearDown() {
        // They run on Main: all done before Main is reset.
        runBlocking {
            scope.coroutineContext.job.cancelAndJoin()
            created.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() }
        }
        Dispatchers.resetMain()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val created = mutableListOf<ViewModel>()

    private suspend fun viewModel(backup: PhotoBackupController? = null, gate: MiniAppGate? = null): PhotobaseSetupViewModel =
        PhotobaseSetupViewModel(gate ?: gate(), backup = backup).also { created += it }

    // Photos' one gate, as Koin holds it for every Photos screen.
    private suspend fun gate(): MiniAppGate {
        if (credentials.getActiveCredentials() == null) {
            credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.example.com"), "photos-token", SecureByteArray(ByteArray(16) { 1 })))
        }
        val permissions = ExtendPermissionViewModel(
            securityContextProvider = SecurityContextProvider(HttpClient(engine), credentials),
            credentialsManager = credentials,
            eventBus = EventBus(),
            config = getPhotobasePermissionExtensionConfig(),
            autoCheck = false,
            showsDialog = false,
        ).also { created += it }
        // A drive the grant always reads, mounted from the start: its mount runs on each of the gate's runs.
        val drive = MiniAppDrive(TargetDrive(Uuid.random(), Uuid.random()), { true }, MutableStateFlow(false), { false }) { mounts++ }
        return MiniAppGate(permissions, signIn, scope, listOf(drive), onNotInstalled = { notInstalled++ }).also { it.start() }
    }

    private suspend fun PhotobaseSetupViewModel.reaches(step: PhotobaseSetupStep) =
        withTimeout(10.seconds) { uiState.first { it.step == step } }

    @Test
    fun withoutASignInItShowsTheSetUpAndAsksNothing() = runBlocking<Unit> {
        val viewModel = viewModel()

        viewModel.reaches(PhotobaseSetupStep.SetUp)

        assertEquals(0, engine.requestHistory.size)
        assertFalse(viewModel.uiState.value.gate.checkFailed, "no check ran, so none failed")
        assertEquals(1, notInstalled, "the uninstall check asks the server whether it was taken out")
    }

    @Test
    fun setUpSignsPhotosInFirstThenOpensIt() = runBlocking<Unit> {
        val viewModel = viewModel()
        viewModel.reaches(PhotobaseSetupStep.SetUp)

        viewModel.gate.setUp()
        viewModel.reaches(PhotobaseSetupStep.Installed)

        assertEquals(1, setUps)
        withTimeout(10.seconds) { while (mounts == 0) delay(20) }
        assertTrue(withdrawn >= 1, "a finished Set up is taken back, so a later sign-in doesn't press again")
    }

    @Test
    fun aSetUpChecksTheGrantAndOpensPhotosEachTime() = runBlocking<Unit> {
        val viewModel = viewModel()
        viewModel.reaches(PhotobaseSetupStep.SetUp)

        signIn(true)
        viewModel.reaches(PhotobaseSetupStep.Installed)

        signIn(false)
        viewModel.reaches(PhotobaseSetupStep.SetUp)
        // The check answers as it did before the sign-out.
        signIn(true)
        viewModel.reaches(PhotobaseSetupStep.Installed)
    }

    @Test
    fun aNewSignInIsNeverOpenedOnTheOldOnesVerdict() = runBlocking<Unit> {
        val viewModel = viewModel()
        signIn(true)
        viewModel.reaches(PhotobaseSetupStep.Installed)
        signIn(false)
        viewModel.reaches(PhotobaseSetupStep.SetUp)
        val checksBefore = engine.requestHistory.size
        granted = false

        val seen = mutableListOf<Boolean>()
        val watching = launch(Dispatchers.Unconfined) { viewModel.uiState.collect { seen += it.gate.granted } }
        signIn(true)
        withTimeout(10.seconds) { while (engine.requestHistory.size == checksBefore) delay(20) }
        viewModel.reaches(PhotobaseSetupStep.Installed)
        delay(300)
        watching.cancel()

        assertFalse(true in seen, "granted on the signed-out sign-in's verdict: $seen")
    }

    @Test
    fun aSignInAfterAWholeAppSignOutIsNeverOpenedOnTheOldOnesVerdict() = runBlocking<Unit> {
        val viewModel = viewModel()
        signIn(true)
        viewModel.reaches(PhotobaseSetupStep.Installed)
        // A whole-app sign-out reads nothing, so nothing needs setting up either.
        token.value = null
        viewModel.reaches(PhotobaseSetupStep.Checking)
        val checksBefore = engine.requestHistory.size
        granted = false

        val seen = mutableListOf<Boolean>()
        val watching = launch(Dispatchers.Unconfined) { viewModel.uiState.collect { seen += it.gate.granted } }
        token.value = "photos-token"
        withTimeout(10.seconds) { while (engine.requestHistory.size == checksBefore) delay(20) }
        viewModel.reaches(PhotobaseSetupStep.Installed)
        delay(300)
        watching.cancel()

        assertFalse(true in seen, "granted on the signed-out identity's verdict: $seen")
    }

    @Test
    fun aSignInLandingBeforeNeedsSetUpCatchesUpIsCheckedNotSentBackToTheSetUp() = runBlocking<Unit> {
        val viewModel = viewModel()
        viewModel.reaches(PhotobaseSetupStep.SetUp)

        // needsSetUp is derived and turns false a moment after the sign-in: here it never does.
        token.value = "photos-token"

        viewModel.reaches(PhotobaseSetupStep.Installed)
        assertEquals(1, notInstalled, "asked once, before the sign-in, and not again after it")
    }

    @Test
    fun aGrantMissingOnASignedInPhotosShowsItWithTheDialogMountsAndLeavesTheQualitiesAlone() = runBlocking<Unit> {
        val db = testDatabase()
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val backup = backupController(db, RecordingTriggers(), scope)
            granted = false
            signIn(true)
            val viewModel = viewModel(backup)

            viewModel.reaches(PhotobaseSetupStep.Installed)
            withTimeout(10.seconds) { viewModel.gate.state.first { it.asking } }
            delay(300)

            // Missing on Photos' own registration is a grant to extend, not an uninstall: backup off stays off after it.
            assertFalse(backup.settings.value.qualityUnconfirmed)
            withTimeout(10.seconds) { while (mounts == 0) delay(20) }
        } finally {
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun aStoredSignInReadLateIsCheckedOnceItIsRead() = runBlocking<Unit> {
        needsSetUp.value = false
        val viewModel = viewModel()
        delay(300)
        assertEquals(PhotobaseSetupStep.Checking, viewModel.uiState.value.step)
        assertEquals(0, engine.requestHistory.size, "nothing to check with yet")

        token.value = "photos-token"
        viewModel.reaches(PhotobaseSetupStep.Installed)
        assertFalse(viewModel.uiState.value.gate.checkFailed)
    }

    @Test
    fun aSignOutWhileAwayInTheOwnerConsoleShowsTheSetUpNotTheSpinner() = runBlocking<Unit> {
        granted = false
        signIn(true)
        val viewModel = viewModel()
        viewModel.reaches(PhotobaseSetupStep.Installed)
        viewModel.gate.openedOwnerConsole()
        viewModel.reaches(PhotobaseSetupStep.Finishing)

        signIn(false)

        viewModel.reaches(PhotobaseSetupStep.SetUp)
    }

    @Test
    fun twoPhotosScreensShareOneGateWithOneMountAndOneNo() = runBlocking<Unit> {
        granted = false
        signIn(true)
        val gate = gate()
        val gallery = viewModel(gate = gate)
        val settings = viewModel(gate = gate)
        gallery.reaches(PhotobaseSetupStep.Installed)
        settings.reaches(PhotobaseSetupStep.Installed)
        withTimeout(10.seconds) { gate.state.first { it.asking } }

        settings.onAction(PhotobaseSetupUiAction.FinishingCancelled)
        withTimeout(10.seconds) { gate.state.first { it.declined } }

        assertFalse(gallery.gate.state.value.asking, "the other screen still asks")
        granted = true
        gallery.gate.resumed()
        withTimeout(10.seconds) { gate.state.first { it.granted } }
        delay(300)
        assertEquals(2, mounts, "once installed, once granted: not once per screen")
    }

    @Test
    fun cancellingFinishingKeepsTheRecheckStillOutFromAskingAgain() = runBlocking<Unit> {
        granted = false
        signIn(true)
        val viewModel = viewModel()
        viewModel.reaches(PhotobaseSetupStep.Installed)
        viewModel.gate.openedOwnerConsole()
        viewModel.gate.permissions.refresh()

        viewModel.onAction(PhotobaseSetupUiAction.FinishingCancelled)
        delay(500)

        assertEquals(PhotobaseSetupStep.Installed, viewModel.uiState.value.step)
        assertFalse(viewModel.gate.state.value.asking, "asked again after Cancel")
    }

    @Test
    fun anOwnerConsoleThatDidNotOpenEndsFinishingAndAsksAgain() = runBlocking<Unit> {
        granted = false
        signIn(true)
        val viewModel = viewModel()
        viewModel.reaches(PhotobaseSetupStep.Installed)
        viewModel.gate.openedOwnerConsole()
        viewModel.reaches(PhotobaseSetupStep.Finishing)

        viewModel.gate.ownerConsoleDidNotOpen()

        viewModel.reaches(PhotobaseSetupStep.Installed)
        withTimeout(10.seconds) { viewModel.gate.state.first { it.asking } }
    }

    @Test
    fun backFromTheOwnerConsoleWithoutAnAnswerEndsFinishingAndAsksAgain() = runBlocking<Unit> {
        granted = false
        signIn(true)
        val viewModel = viewModel()
        viewModel.reaches(PhotobaseSetupStep.Installed)
        viewModel.gate.openedOwnerConsole()
        viewModel.reaches(PhotobaseSetupStep.Finishing)

        viewModel.gate.resumed()

        viewModel.reaches(PhotobaseSetupStep.Installed)
        withTimeout(10.seconds) { viewModel.gate.state.first { it.asking } }
    }
}
