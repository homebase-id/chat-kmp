package id.homebase.core.ui.screens.filesync

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.connections.CircleShareKeyProvider
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.peer.PeerDriveQueryProvider
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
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
    private val sharing = FilesyncSharing(
        http, appCredentials,
        ConnectionNetworkProvider(http, appCredentials), CircleShareKeyProvider(http, appCredentials),
        PeerDriveQueryProvider(http, appCredentials), DriveQueryProvider(http, appCredentials),
        DriveUploadProvider(http, appCredentials, NoFiles),
    )

    // Never the machine's real secure storage: a dev app's Filesync sign-in lives there.
    private val stored = mutableMapOf<String, String>()

    @BeforeTest
    fun keepTheSignInInMemory() {
        FilesyncSession.store = object : FilesyncSession.Store {
            override fun get(key: String) = stored[key]
            override fun put(key: String, value: String) { stored[key] = value }
            override fun remove(key: String) { stored.remove(key) }
        }
    }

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

    @Test
    fun aPermissionPageTheBrowserBlocksStopsTheSpinnerAndOpensAtTheNextPress() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()

        controller.turnOn()
        assertEquals(FilesyncUiEvent.OpenSharingPage(signInPage), opened())
        assertTrue(state.turningOn)

        // Nothing is pressed in the app between the sign-in window closing and the owner's page opening.
        theSignInWindowReturns()
        assertEquals(FilesyncUiEvent.OpenSharingPage(permissionPage), opened())
        controller.pageBlocked(permissionPage)

        assertFalse(state.turningOn, "it stops spinning")
        assertTrue(state.needsPermission, "and asks for the press")
        assertEquals(permissionPage, state.blocked, "which opens this page")
        assertFalse(state.on)

        controller.turnOn()
        assertNull(opened(), "the screen opens it inside the press: nothing is read first")
        assertTrue(state.turningOn)
        assertNull(state.blocked)

        steps.missingPermissionsPage = null
        controller.ownerAnswered(canceled = false)
        assertTrue(state.on)
        assertFalse(state.turningOn)
        assertFalse(state.needsPermission)
    }

    @Test
    fun aSignInWindowTheBrowserBlocksStopsTheSpinnerAndOpensAtTheNextPress() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()

        controller.turnOn()
        assertEquals(FilesyncUiEvent.OpenSharingPage(signInPage), opened())
        controller.pageBlocked(signInPage)

        assertFalse(state.turningOn)
        assertEquals(signInPage, state.blocked)

        controller.turnOn()
        assertNull(opened())
        assertTrue(state.turningOn)

        // The window the press opened is the one whose answer turns sharing on.
        steps.missingPermissionsPage = null
        theSignInWindowReturns()
        assertTrue(state.on)
    }

    @Test
    fun aPageBlockedAgainAtThePressIsKeptForTheNextOne() = runTest(UnconfinedTestDispatcher()) {
        val controller = controller()
        controller.turnOn()
        opened()
        controller.pageBlocked(signInPage)

        controller.turnOn()
        controller.pageBlocked(signInPage)

        assertFalse(state.turningOn)
        assertEquals(signInPage, state.blocked)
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
    fun theDialogAsksForThePermissionAndItsPressOpensTheBlockedPage() = runDesktopComposeUiTest(1024, 768) {
        val done = mutableListOf<Any>()
        setContent {
            MaterialTheme { FilesyncShareWithSheet(asked.copy(needsPermission = true, blocked = permissionPage), onOpenPage = { done += it }) { done += it } }
        }

        onNodeWithText("Drive needs more permission to share files. Your Homebase will ask you to grant it.").assertIsDisplayed()
        onAllNodes(spinners).assertCountEquals(0)
        onNodeWithText("Grant permission").assertIsDisplayed()
        onNodeWithTag(FILESYNC_TURN_ON_SHARING_TAG).performClick()
        // In this order: the controller is waiting for the page's answer before the page can give one.
        assertEquals(listOf(FilesyncUiAction.TurnOnSharing, permissionPage), done)
    }

    @Test
    fun theDialogSaysTheSignInWindowWasBlockedAndContinueOpensIt() = runDesktopComposeUiTest(1024, 768) {
        val opened = mutableListOf<FilesyncSharingPage>()
        setContent { MaterialTheme { FilesyncShareWithSheet(asked.copy(blocked = signInPage), onOpenPage = { opened += it }) {} } }

        onNodeWithTag(FILESYNC_SIGN_IN_BLOCKED_TAG).assertIsDisplayed()
        onAllNodes(spinners).assertCountEquals(0)
        onNodeWithText("Continue").performClick()
        assertEquals(listOf(signInPage), opened)
    }

    @Test
    fun withNothingBlockedThePressOnlyTurnsSharingOn() = runDesktopComposeUiTest(1024, 768) {
        val done = mutableListOf<Any>()
        setContent { MaterialTheme { FilesyncShareWithSheet(asked, onOpenPage = { done += it }) { done += it } } }

        onNodeWithTag(FILESYNC_TURN_ON_SHARING_TAG).performClick()
        assertEquals(listOf<Any>(FilesyncUiAction.TurnOnSharing), done)
    }
}
