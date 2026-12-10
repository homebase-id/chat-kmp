package id.homebase.core.ui.screens.filesync

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.UnauthorizedException
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.core.ui.screens.privatedrive.SignInAgainLauncher
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Turning sharing on opens up to two pages in the browser, and a browser opens a window only from a press. */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class FilesyncSharingTurnOnTest {
    private val frodo = OdinId("frodo.test")
    private val signInPage = FilesyncSharingPage(FilesyncSharingPage.Kind.SignIn, "https://frodo.test/api/v2/youauth/authorize")

    // As on desktop: each built address returns to a port that lives until its page answers.
    private fun permissionPage(built: Int) = FilesyncSharingPage(FilesyncSharingPage.Kind.Permission, "https://frodo.test/owner/appupdate?return=$built")

    private class Steps(val signInPage: String) : FilesyncSharingSteps {
        var signedIn: (suspend (Boolean) -> Unit)? = null
        var lacksPermission = true
        var readFails = false
        var reads = 0
        var built = 0
        var gate: CompletableDeferred<Unit>? = null
        var refused = false

        override suspend fun restore() = false
        override suspend fun signInUrl(onDone: suspend (Boolean) -> Unit) = signInPage.also { signedIn = onDone }
        override suspend fun permission(): FilesyncSharingPermission? {
            reads++
            gate?.await()
            if (refused) throw UnauthorizedException()
            if (readFails) return null
            return FilesyncSharingPermission(if (lacksPermission) ({ "https://frodo.test/owner/appupdate?return=${++built}" }) else null)
        }
    }

    private val steps = Steps(signInPage.url)
    @Volatile private var state = FilesyncSharingState()
    private val events = Channel<FilesyncUiEvent>(Channel.UNLIMITED)

    // Once sharing is on it reads who it's shared with: nothing here answers, and nothing here asserts on it.
    @Volatile private var answer = HttpStatusCode.ServiceUnavailable
    private val http = HttpClient(MockEngine { respondError(answer) })
    private val appCredentials = CredentialsManager()
    private val sharing = filesyncSharing(http, appCredentials)

    @BeforeTest
    fun keepTheSignInInMemory() { keepFilesyncSignInInMemory() }

    @AfterTest
    fun signOut() {
        runBlocking { FilesyncSession.forget() }
        http.close()
    }

    private fun TestScope.controller() = FilesyncSharingController(
        backgroundScope, sharing, steps,
        handles = { emptyMap() },
        listFolders = { FilesyncNodes(emptyMap(), emptyMap()) },
        tell = { _, _ -> emptyList() },
        writeScope = backgroundScope,
        state = { state },
        update = { change -> state = change(state) },
        send = events::send,
    )

    private fun opened() = events.tryReceive().getOrNull()

    private suspend fun signInToFilesync() =
        FilesyncSession.session.use(ApiCredentials.create(frodo, "filesync-token", SecureByteArray(ByteArray(16) { 2 })), ByteArray(16) { 3 })

    private suspend fun theSignInWindowReturns() {
        signInToFilesync()
        steps.signedIn!!(true)
    }

    private suspend fun FilesyncSharingController.signedInAndThePermissionPageBlocked() {
        assertNull(turnOn())
        assertEquals(FilesyncUiEvent.OpenSharingPage(signInPage), opened())
        // Nothing is pressed in the app between the sign-in window closing and the owner's page opening.
        theSignInWindowReturns()
        assertEquals(FilesyncUiEvent.OpenSharingPage(permissionPage(1)), opened())
        pageBlocked(permissionPage(1))
    }

    @Test
    fun aPermissionPageTheBrowserBlocksStopsTheSpinnerAndOpensAtTheNextPress() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()

        assertFalse(state.turningOn, "it stops spinning")
        assertTrue(state.needsPermission, "and asks for the press")
        assertFalse(state.pageFailed, "no press had tried to open it")
        assertFalse(state.on)

        val reads = steps.reads
        assertEquals(permissionPage(2), controller.turnOn(), "for the screen to open inside the press, at a fresh address")
        assertEquals(reads, steps.reads, "nothing is read first")
        assertNull(opened())
        assertTrue(state.turningOn)

        steps.lacksPermission = false
        controller.ownerAnswered(canceled = false)
        assertTrue(state.on)
        assertFalse(state.turningOn)
        assertFalse(state.needsPermission)
    }

    @Test
    fun aSignInAPressReplacedDoesNotFailTheOneThatReplacedIt() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        assertNull(controller.turnOn())
        val first = steps.signedIn!!
        events.tryReceive()
        // Back without finishing, pressed again: a new sign-in starts, and the first is dropped.
        controller.resumed()
        assertNull(controller.turnOn())
        events.tryReceive()

        first(false)

        assertNull(opened(), "no error for the sign-in the press replaced")
        assertTrue(state.turningOn, "the new sign-in is still out")
    }

    @Test
    fun aGrantMadeWhileThePageWasBlockedTurnsSharingOnAtTheReturn() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()

        // Granted on a page opened another way, such as from the browser's own blocked-window notice.
        steps.lacksPermission = false
        controller.resumed()

        assertTrue(state.on)
    }

    @Test
    fun anAnswerArrivingWhileTheReturnReadsFinishesTurningOnOnce() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()
        steps.lacksPermission = false
        val reads = steps.reads

        steps.gate = CompletableDeferred()
        controller.resumed()
        controller.ownerAnswered(canceled = false)
        steps.gate!!.complete(Unit)

        assertTrue(state.on)
        assertFalse(state.turningOn)
        assertEquals(reads + 2, steps.reads, "the return's read and the answer's, with no third")
    }

    @Test
    fun closingTheSheetForgetsAPageThatNeverOpenedAndStopsReadingAtEachReturn() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()

        controller.dismiss()
        val reads = steps.reads
        controller.resumed()
        assertEquals(reads, steps.reads)

        assertNull(controller.turnOn(), "the press reads the permission first again")
        assertEquals(FilesyncUiEvent.OpenSharingPage(permissionPage(2)), opened())
    }

    @Test
    fun closingTheSheetAfterAPressOpenedThePageStillHearsItsAnswer() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()
        assertEquals(permissionPage(2), controller.turnOn())

        controller.dismiss()
        steps.lacksPermission = false
        controller.ownerAnswered(canceled = false)

        assertTrue(state.on)
    }

    @Test
    fun aFailureLeavesNoPageKeptThatNothingWaitsFor() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()

        // A late answer from an older sign-in window: it failed.
        steps.signedIn!!(false)

        assertNull(controller.turnOn(), "the press reads the permission again")
    }

    @Test
    fun revokedWhileTheOwnersPageIsOutNothingWaitsForItAnyMore() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()

        // The return's read is refused, and so is Filesync's own check that follows it.
        answer = HttpStatusCode.Unauthorized
        steps.refused = true
        controller.resumed()
        withContext(Dispatchers.Default) { withTimeout(10.seconds) { while (state.needsPermission) delay(10.milliseconds) } }
        assertFalse(FilesyncSession.session.signedIn.value)

        steps.refused = false
        val reads = steps.reads
        controller.resumed()
        controller.ownerAnswered(canceled = false)
        assertEquals(reads, steps.reads)
    }

    @Test
    fun signedInMeanwhileAKeptSignInWindowIsNotOpenedAgain() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.turnOn()
        controller.pageBlocked(signInPage)
        while (opened() != null) Unit

        signInToFilesync()

        assertNull(controller.turnOn())
        assertEquals(FilesyncUiEvent.OpenSharingPage(permissionPage(1)), opened())
    }

    @Test
    fun signedOutMeanwhileThePressSignsInInsteadOfOpeningTheOwnersPage() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()

        FilesyncSession.forget()

        assertNull(controller.turnOn())
        assertEquals(FilesyncUiEvent.OpenSharingPage(signInPage), opened())
    }

    @Test
    fun aPageBlockedAtAPressSaysSoUntilTheNextPress() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()

        controller.pageBlocked(controller.turnOn()!!)
        assertFalse(state.turningOn)
        assertTrue(state.pageFailed)

        assertEquals(permissionPage(3), controller.turnOn())
        assertFalse(state.pageFailed)
    }

    @Test
    fun anAnswerFromThePageEndsSayingItDidntOpen() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()
        controller.pageBlocked(controller.turnOn()!!)
        assertTrue(state.pageFailed)

        // Opened another way after all, and cancelled there.
        controller.ownerAnswered(canceled = true)

        assertFalse(state.pageFailed)
    }

    @Test
    fun aReadThatFailsKeepsThePageThePressOpens() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()

        steps.readFails = true
        controller.resumed()

        assertEquals(permissionPage(2), controller.turnOn())
    }

    @Test
    fun aSignInWindowBlockedAtItsPressOpensAtTheNextOne() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()

        assertNull(controller.turnOn())
        assertEquals(FilesyncUiEvent.OpenSharingPage(signInPage), opened())
        controller.pageBlocked(signInPage)
        assertFalse(state.turningOn)
        assertTrue(state.pageFailed)

        assertEquals(signInPage, controller.turnOn())
        assertTrue(state.turningOn)

        // The window the press opened is the one whose answer turns sharing on.
        steps.lacksPermission = false
        theSignInWindowReturns()
        assertTrue(state.on)
    }

    @Test
    fun aSignInWindowThatAnsweredIsNeverOpenedAgain() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.turnOn()
        controller.pageBlocked(signInPage)
        controller.turnOn()
        steps.readFails = true
        theSignInWindowReturns()
        assertFalse(state.turningOn)
        while (opened() != null) Unit

        steps.readFails = false
        assertNull(controller.turnOn(), "it reads the permissions again instead")
        assertEquals(FilesyncUiEvent.OpenSharingPage(permissionPage(1)), opened())
    }

    @Test
    fun afterACancelThePressReadsThePermissionAgain() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.turnOn()
        theSignInWindowReturns()
        while (opened() != null) Unit

        controller.ownerAnswered(canceled = true)
        assertFalse(state.turningOn)
        assertTrue(state.needsPermission)

        assertNull(controller.turnOn())
        assertEquals(FilesyncUiEvent.OpenSharingPage(permissionPage(2)), opened(), "still missing: its page, at a fresh address")

        // Granted elsewhere before the next press: sharing turns on and no page opens.
        controller.ownerAnswered(canceled = true)
        steps.lacksPermission = false
        assertNull(controller.turnOn())
        assertNull(opened())
        assertTrue(state.on)
    }

    @Test
    fun tryAgainAfterAFailedReadReadsAgainAndMovesThePickerOnToTheGrant() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        signInToFilesync()
        state = state.copy(on = true)
        steps.readFails = true
        controller.ask(asked.shareWith!!)
        assertTrue(state.offerFailed)

        steps.readFails = false
        assertNull(controller.turnOn(), "the last read failed, so no page is known")
        assertEquals(FilesyncUiEvent.OpenSharingPage(permissionPage(1)), opened())
        assertEquals(emptyList(), state.offered, "the picker asks for the grant")
        assertFalse(state.offerFailed)
    }

    @Test
    fun askingAgainForgetsThatAPageDidntOpen() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        state = state.copy(pageFailed = true)

        controller.ask(asked.shareWith!!)

        assertFalse(state.pageFailed)
    }

    @Test
    fun aBlockedPageNothingWaitsForChangesNothing() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        state = state.copy(turningOn = true)

        controller.pageBlocked(permissionPage(1))
        controller.pageBlocked(signInPage)

        assertEquals(FilesyncSharingState(turningOn = true), state)
        assertNull(opened())
    }

    private val asked = FilesyncSharingState(shareWith = listOf(FilesyncNode(Uuid.random(), Uuid.random(), isFolder = true, name = "Team", modifiedMs = null, sizeBytes = null)))
    private val spinners = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)

    @Test
    fun theDialogAsksForThePermissionWithAPressInsteadOfSpinning() = runDesktopComposeUiTest(1024, 768) {
        var presses = 0
        setContent { MaterialTheme { FilesyncShareWithSheet(asked.copy(needsPermission = true), onTurnOn = { presses++ }) {} } }

        onNodeWithText("Drive needs more permission to share files. Your Homebase will ask you to grant it.").assertIsDisplayed()
        onAllNodes(spinners).assertCountEquals(0)
        onAllNodes(hasTestTag(FILESYNC_PAGE_NOT_OPENED_TAG)).assertCountEquals(0)
        onNodeWithText("Grant permission").assertIsDisplayed()
        onNodeWithTag(FILESYNC_TURN_ON_SHARING_TAG).performClick()
        assertEquals(1, presses)
    }

    @Test
    fun theDialogSaysAPressDidntOpenThePage() = runDesktopComposeUiTest(1024, 768) {
        setContent { MaterialTheme { FilesyncShareWithSheet(asked.copy(pageFailed = true), onTurnOn = {}) {} } }

        onNodeWithTag(FILESYNC_PAGE_NOT_OPENED_TAG).assertIsDisplayed()
        onAllNodes(spinners).assertCountEquals(0)
    }

    @Test
    fun aPageThePlatformWontOpenIsHandedBackAndNotKeptForTheSignInAgainBanner() = runDesktopComposeUiTest(1024, 768) {
        val blocked = mutableListOf<FilesyncSharingPage>()
        val signIn = SignInAgainLauncher(launch = { false }, onCallback = {})
        lateinit var open: (FilesyncSharingPage) -> Unit
        setContent { open = rememberSharingPageOpener(signIn) { blocked += it } }
        // Desktop refuses a URL with no scheme: its openUrl failing, as a blocked window does on the web.
        val unopenable = permissionPage(1).copy(url = "frodo.test/owner/appupdate")

        runOnIdle {
            open(signInPage)
            open(unopenable)
        }

        assertEquals(listOf(signInPage, unopenable), blocked)
        assertNull(signIn.blockedUrl)
    }
}
