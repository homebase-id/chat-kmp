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
import kotlin.uuid.Uuid
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

/** Turning sharing on opens up to two pages in the browser, and a browser opens a window only from a press. */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class FilesyncSharingTurnOnTest {
    private val frodo = OdinId("frodo.test")
    private val signInPage = FilesyncSharingPage(FilesyncSharingPage.Kind.SignIn, "https://frodo.test/api/v2/youauth/authorize")
    private val permissionPage = FilesyncSharingPage(FilesyncSharingPage.Kind.Permission, "https://frodo.test/owner/appupdate")

    private class Steps(var missingPermissionsPage: String?, val signInPage: String) : FilesyncSharingSteps {
        var signedIn: (suspend (Boolean) -> Unit)? = null

        override suspend fun restore() = false
        override suspend fun signInUrl(onDone: suspend (Boolean) -> Unit) = signInPage.also { signedIn = onDone }
        override suspend fun missingPermissionsUrl() = missingPermissionsPage
        override suspend fun lacksPermission() = missingPermissionsPage != null
    }

    private val steps = Steps(permissionPage.url, signInPage.url)
    private var state = FilesyncSharingState()
    private val events = Channel<FilesyncUiEvent>(Channel.UNLIMITED)

    // Once sharing is on it reads who it's shared with: nothing here answers, and nothing here asserts on it.
    private val http = HttpClient(MockEngine { respondError(HttpStatusCode.ServiceUnavailable) })
    private val appCredentials = CredentialsManager()
    private val sharing = filesyncSharing(http, appCredentials)

    @BeforeTest
    fun keepTheSignInInMemory() = keepFilesyncSignInInMemory()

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
        state = { state },
        update = { change -> state = change(state) },
        send = events::send,
    )

    private fun opened() = events.tryReceive().getOrNull()

    private suspend fun theSignInWindowReturns() {
        FilesyncSession.use(ApiCredentials.create(frodo, "filesync-token", SecureByteArray(ByteArray(16) { 2 })), ByteArray(16) { 3 })
        steps.signedIn!!(true)
    }

    private suspend fun FilesyncSharingController.signedInAndThePermissionPageBlocked() {
        turnOn()
        assertEquals(FilesyncUiEvent.OpenSharingPage(signInPage), opened())
        // Nothing is pressed in the app between the sign-in window closing and the owner's page opening.
        theSignInWindowReturns()
        assertEquals(FilesyncUiEvent.OpenSharingPage(permissionPage), opened())
        pageBlocked(permissionPage)
    }

    @Test
    fun aPermissionPageTheBrowserBlocksStopsTheSpinnerAndOpensAtTheNextPress() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()

        assertFalse(state.turningOn, "it stops spinning")
        assertEquals(permissionPage, state.page, "and the next press opens this page")
        assertFalse(state.pageFailed, "which no press had tried to open")
        assertFalse(state.on)

        controller.turnOn(opening = permissionPage)
        assertNull(opened(), "the screen opens it inside the press: nothing is read first")
        assertTrue(state.turningOn)

        steps.missingPermissionsPage = null
        controller.ownerAnswered(canceled = false)
        assertTrue(state.on)
        assertFalse(state.turningOn)
        assertNull(state.page)
    }

    @Test
    fun aGrantMadeWhileThePageWasBlockedTurnsSharingOnAtTheReturn() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()

        // Granted on a page opened another way, such as from the browser's own blocked-window notice.
        steps.missingPermissionsPage = null
        controller.resumed()

        assertTrue(state.on)
        assertNull(state.page)
    }

    @Test
    fun aPageBlockedAtAPressSaysSoAndIsKeptForTheNextOne() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.signedInAndThePermissionPageBlocked()

        controller.turnOn(opening = permissionPage)
        controller.pageBlocked(permissionPage)

        assertFalse(state.turningOn)
        assertTrue(state.pageFailed)
        assertEquals(permissionPage, state.page)

        controller.turnOn(opening = permissionPage)
        assertFalse(state.pageFailed, "said until the next press")
    }

    @Test
    fun aSignInWindowBlockedAtItsPressOpensAtTheNextOne() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()

        controller.turnOn()
        assertEquals(FilesyncUiEvent.OpenSharingPage(signInPage), opened())
        controller.pageBlocked(signInPage)

        assertFalse(state.turningOn)
        assertTrue(state.pageFailed)
        assertEquals(signInPage, state.page)

        controller.turnOn(opening = signInPage)
        assertNull(opened())
        assertTrue(state.turningOn)

        // The window the press opened is the one whose answer turns sharing on.
        steps.missingPermissionsPage = null
        theSignInWindowReturns()
        assertTrue(state.on)
    }

    @Test
    fun aCancelledPermissionPageOpensAtTheNextPressWithNothingReadFirst() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.turnOn()
        theSignInWindowReturns()

        controller.ownerAnswered(canceled = true)

        assertFalse(state.turningOn)
        assertEquals(permissionPage, state.page)
        assertFalse(state.pageFailed)
    }

    @Test
    fun aPermissionGrantedMeanwhileLeavesNoPageToOpen() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        state = state.copy(on = true, page = permissionPage, pageFailed = true)
        steps.missingPermissionsPage = null

        controller.ask(asked.shareWith!!)

        assertNull(state.page, "or a later Try again would open the owner's page")
        assertFalse(state.pageFailed)
    }

    @Test
    fun aBlockedPageNothingWaitsForChangesNothing() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        state = state.copy(turningOn = true)

        controller.pageBlocked(permissionPage)
        controller.pageBlocked(signInPage)

        assertEquals(FilesyncSharingState(turningOn = true), state)
        assertNull(opened())
    }

    private val asked = FilesyncSharingState(shareWith = listOf(FilesyncNode(Uuid.random(), Uuid.random(), isFolder = true, name = "Team", modifiedMs = null, sizeBytes = null)))
    private val spinners = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)

    @Test
    fun theDialogAsksForThePermissionAndItsPressOpensThePage() = runDesktopComposeUiTest(1024, 768) {
        val done = mutableListOf<Any>()
        setContent { MaterialTheme { FilesyncShareWithSheet(asked.copy(page = permissionPage), onOpenPage = { done += it }) { done += it } } }

        onNodeWithText("Drive needs more permission to share files. Your Homebase will ask you to grant it.").assertIsDisplayed()
        onAllNodes(spinners).assertCountEquals(0)
        onAllNodes(hasTestTag(FILESYNC_PAGE_NOT_OPENED_TAG)).assertCountEquals(0)
        onNodeWithText("Grant permission").assertIsDisplayed()
        onNodeWithTag(FILESYNC_TURN_ON_SHARING_TAG).performClick()
        // In this order: the controller is waiting for the page's answer before the page can give one.
        assertEquals(listOf(FilesyncUiAction.TurnOnSharing(opening = permissionPage), permissionPage), done)
    }

    @Test
    fun theDialogSaysAPressDidntOpenThePageAndTheNextPressOpensIt() = runDesktopComposeUiTest(1024, 768) {
        val opened = mutableListOf<FilesyncSharingPage>()
        setContent { MaterialTheme { FilesyncShareWithSheet(asked.copy(page = signInPage, pageFailed = true), onOpenPage = { opened += it }) {} } }

        onNodeWithTag(FILESYNC_PAGE_NOT_OPENED_TAG).assertIsDisplayed()
        onAllNodes(spinners).assertCountEquals(0)
        onNodeWithTag(FILESYNC_TURN_ON_SHARING_TAG).performClick()
        assertEquals(listOf(signInPage), opened)
    }

    @Test
    fun withNoPageKnownThePressOnlyTurnsSharingOn() = runDesktopComposeUiTest(1024, 768) {
        val done = mutableListOf<Any>()
        setContent { MaterialTheme { FilesyncShareWithSheet(asked, onOpenPage = { done += it }) { done += it } } }

        onNodeWithTag(FILESYNC_TURN_ON_SHARING_TAG).performClick()
        assertEquals(listOf<Any>(FilesyncUiAction.TurnOnSharing()), done)
    }

    @Test
    fun aPageThePlatformWontOpenIsHandedBackAndNotKeptForTheSignInAgainBanner() = runDesktopComposeUiTest(1024, 768) {
        val blocked = mutableListOf<FilesyncSharingPage>()
        val signIn = SignInAgainLauncher(launch = { false }, onCallback = {})
        lateinit var open: (FilesyncSharingPage) -> Unit
        setContent { open = rememberSharingPageOpener(signIn) { blocked += it } }
        // Desktop refuses a URL with no scheme: its openUrl failing, as a blocked window does on the web.
        val unopenable = permissionPage.copy(url = "frodo.test/owner/appupdate")

        runOnIdle {
            open(signInPage)
            open(unopenable)
        }

        assertEquals(listOf(signInPage, unopenable), blocked)
        assertNull(signIn.blockedUrl)
    }
}
