package id.homebase.core.ui.screens.filesync

import androidx.compose.material3.SnackbarDuration
import id.homebase.core.widget.ScreenSnackbarHost
import id.homebase.core.contacts.ProvidePeopleNames
import kotlin.test.assertNotNull
import id.homebase.core.contacts.ContactService
import id.homebase.api.client.contacts.ContactsProvider
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.api.client.contacts.ContactName
import id.homebase.api.client.contacts.ContactContent
import id.homebase.api.common.SecureByteArray
import id.homebase.api.client.auth.ApiCredentials
import io.ktor.http.headersOf
import io.ktor.http.ContentType
import io.ktor.client.engine.mock.respond
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.core.contacts.ConnectionCacheRepository
import id.homebase.core.contacts.ConnectionService
import id.homebase.core.feed.newInMemoryJdbcDriver
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

// filesync_share_note's English text: the field below the list.
private const val NOTE_LABEL = "Message (optional)"

@OptIn(ExperimentalTestApi::class)
class FilesyncSharingSheetsTest {
    private val scope = CoroutineScope(SupervisorJob())
    // Only a contact save answers, with the ID it needs; everything else fails, so no connections are listed.
    private val http = HttpClient(MockEngine { request ->
        if (!request.url.encodedPath.endsWith("/contacts")) {
            respondError(HttpStatusCode.InternalServerError)
        } else {
            respond(
                """{"uniqueId":"${Uuid.random()}","versionTag":"${Uuid.random()}"}""",
                HttpStatusCode.OK,
                headersOf("Content-Type", ContentType.Application.Json.toString()),
            )
        }
    })
    private val database = DatabaseManager({ newInMemoryJdbcDriver() })
    private val credentials = CredentialsManager()
    private lateinit var contacts: ContactRepository
    private lateinit var contactService: ContactService

    // rememberPeople injects the ConnectionService, ProvidePeopleNames the ContactService; a person's row its avatar's resolver and image loader.
    @BeforeTest
    fun koin() {
        runBlocking {
            credentials.setActiveCredentials(ApiCredentials.create(OdinId("self.example.com"), "token", SecureByteArray(ByteArray(16))))
        }
        val eventBus = EventBus()
        val connections = ConnectionService(
            provider = ConnectionNetworkProvider(http, credentials),
            appOf = { null },
            eventBus = eventBus,
            scope = scope,
            cache = ConnectionCacheRepository(database, credentials),
        )
        contacts = ContactRepository(
            contactsProvider = ContactsProvider(http, credentials) { _, _ -> null },
            contactPayloadReader = { _, _, _ -> null },
            databaseManager = database,
            credentialsManager = credentials,
            eventBus = eventBus,
            scope = scope,
        )
        contactService = ContactService(contacts, connections, scope)
        stopKoin()
        startKoin {
            modules(module {
                single { contactService }
                single { AvatarResolver(MutableStateFlow(emptyList())) }
                single { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
                single { connections }
            })
        }
    }

    @AfterTest
    fun stop() {
        stopKoin()
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        http.close()
        database.close()
    }

    private fun ComposeUiTest.longListSheet() {
        val sharing = FilesyncSharingState(
            on = true,
            offered = FilesyncAccess.entries,
            recipients = (1..20).map { FilesyncAudience.Group(Uuid.random(), "Group $it", listOf(OdinId("member$it.example.com"))) },
        )
        setContent { MaterialTheme { FilesyncShareWithSheet(sharing, SnackbarHostState(), onTurnOn = {}) {} } }
    }

    // boundsInRoot is what's left after clipping: a button cut by the sheet's edge shows less than it measures.
    private fun ComposeUiTest.assertButtonShownWhole(tag: String, name: String) {
        val shown = onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.height
        val minimum = with(density) { ButtonDefaults.MinHeight.toPx() }
        assertTrue(shown >= minimum, "${shown}px of the $name button is shown, under ${minimum}px")
    }

    private fun ComposeUiTest.assertTheShareButtonIsWholeAndShown() = assertButtonShownWhole(FILESYNC_SHARE_SEND_TAG, "Share")

    private fun ComposeUiTest.assertTheListAndItsButtonsAreShown() {
        onNodeWithText("Group 1").assertIsDisplayed()
        assertTheShareButtonIsWholeAndShown()
    }

    @Test
    fun aLongListLeavesTheShareButtonWhole() = runDesktopComposeUiTest(1024, 768) {
        longListSheet()
        assertTheListAndItsButtonsAreShown()
    }

    @Test
    fun aShortWindowScrollsTheSheetRatherThanSqueezeTheButtons() = runDesktopComposeUiTest(1024, 420) {
        longListSheet()
        assertTheListAndItsButtonsAreShown()
        onNodeWithText(NOTE_LABEL, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        assertTheShareButtonIsWholeAndShown()
    }

    @Test
    fun onAPhoneTheSheetKeepsItsButtonsToo() = runDesktopComposeUiTest(360, 560) {
        longListSheet()
        assertTheListAndItsButtonsAreShown()
    }

    private fun ComposeUiTest.bigGroupMembersSheet() {
        val group = FilesyncAudience.Group(Uuid.random(), "Big group", (1..30).map { OdinId("member$it.example.com") })
        setContent { MaterialTheme { GroupMembersSheet(group, onDismiss = {}, onSave = {}) } }
    }

    private fun ComposeUiTest.assertTheGroupSaveButtonIsWholeAndShown() = assertButtonShownWhole(FILESYNC_GROUP_SAVE_TAG, "Save")

    // Names sort as text, so member9 comes last.
    private fun ComposeUiTest.assertTheFirstAndLastMembersCanBeReached() {
        onNodeWithText("member1.example.com").assertIsDisplayed()
        onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(hasText("member9.example.com"))
        onNodeWithText("member9.example.com").performScrollTo().assertIsDisplayed()
        assertTheGroupSaveButtonIsWholeAndShown()
    }

    @Test
    fun aBigGroupInAShortWindowLeavesSaveWhole() = runDesktopComposeUiTest(1024, 420) {
        bigGroupMembersSheet()
        assertTheGroupSaveButtonIsWholeAndShown()
        assertTheFirstAndLastMembersCanBeReached()
    }

    @Test
    fun aBigGroupOnAPhoneLeavesSaveWhole() = runDesktopComposeUiTest(360, 560) {
        bigGroupMembersSheet()
        assertTheGroupSaveButtonIsWholeAndShown()
        assertTheFirstAndLastMembersCanBeReached()
    }

    @Test
    fun peopleShowByTheirContactNameAndAreFoundAndSortedByIt() = runDesktopComposeUiTest(1024, 800) {
        runBlocking {
            assertNotNull(contacts.save(ContactContent(odinId = "aaa.example.com", name = ContactName(displayName = "Zoe"))))
            assertNotNull(contacts.save(ContactContent(odinId = "zzz.example.com", name = ContactName(displayName = "Alice"))))
        }
        contactService.start()
        val group = FilesyncAudience.Group(Uuid.random(), "Two", listOf(OdinId("aaa.example.com"), OdinId("zzz.example.com")))
        setContent { MaterialTheme { ProvidePeopleNames { GroupMembersSheet(group, onDismiss = {}, onSave = {}) } } }
        waitUntil(timeoutMillis = 5_000) { listOf("Alice", "Zoe").all { onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() } }

        val top = { text: String -> onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top }
        assertTrue(top("Alice") < top("Zoe"), "sorted by the name shown, not the Homebase ID")
        onNodeWithText("aaa.example.com").assertExists("the ID stays under the name")

        onNode(hasSetTextAction()).performTextInput("Ali")
        onNodeWithText("Alice").assertIsDisplayed()
        onNodeWithText("Zoe").assertDoesNotExist()
    }

    @Test
    fun aGroupIsFoundByAMembersContactName() = runDesktopComposeUiTest(1024, 800) {
        runBlocking { assertNotNull(contacts.save(ContactContent(odinId = "zzz.example.com", name = ContactName(displayName = "Alice")))) }
        contactService.start()
        val sharing = FilesyncSharingState(
            on = true,
            offered = FilesyncAccess.entries,
            recipients = listOf(FilesyncAudience.Group(Uuid.random(), "Team", listOf(OdinId("zzz.example.com"))), FilesyncAudience.Group(Uuid.random(), "Other", listOf(OdinId("b.example.com")))),
        )
        setContent { MaterialTheme { ProvidePeopleNames { FilesyncShareWithSheet(sharing, SnackbarHostState(), onTurnOn = {}) {} } } }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Alice").fetchSemanticsNodes().isNotEmpty() }

        onAllNodes(hasSetTextAction()).onFirst().performTextInput("Ali")
        onNodeWithText("Team").assertIsDisplayed()
        onNodeWithText("Other").assertDoesNotExist()
    }

    private val todd = FilesyncAudience.Person(OdinId("todd.example.com"))
    private val both = FilesyncAudience.Group(Uuid.random(), "Todd and Bishwa", listOf(OdinId("todd.example.com"), OdinId("bishwa.example.com")))

    private fun ComposeUiTest.sharedWithView(sharing: FilesyncSharingState, actions: MutableList<FilesyncUiAction> = mutableListOf()) {
        setContent { MaterialTheme { ProvidePeopleNames { FilesyncShareView(sharing, transfer = null, uploads = emptyList()) { actions += it } } } }
    }

    @Test
    fun stopSharingWithAGroupAsksFirstAndThenEndsEverything() = runDesktopComposeUiTest(1024, 768) {
        val actions = mutableListOf<FilesyncUiAction>()
        sharedWithView(FilesyncSharingState(on = true, recipient = both, recipientFiles = emptyList()), actions)

        onNodeWithTag(FILESYNC_STOP_ALL_TAG).performClick()
        onNodeWithText("Stop sharing with Todd and Bishwa?").assertIsDisplayed()
        assertEquals(emptyList(), actions, "nothing ends before the answer")

        onAllNodesWithText("Stop sharing").onLast().performClick()
        assertEquals(listOf<FilesyncUiAction>(FilesyncUiAction.StopSharingAll), actions)
        onNodeWithText("Stop sharing with Todd and Bishwa?").assertDoesNotExist()
    }

    @Test
    fun aPersonHasStopSharingTooAndCancelEndsNothing() = runDesktopComposeUiTest(1024, 768) {
        val actions = mutableListOf<FilesyncUiAction>()
        sharedWithView(FilesyncSharingState(on = true, recipient = todd, recipientFiles = emptyList()), actions)

        onNodeWithTag(FILESYNC_STOP_ALL_TAG).performClick()
        onNodeWithText("Cancel").performClick()

        assertEquals(emptyList(), actions)
    }

    @Test
    fun whileItStopsTheButtonIsBusyAndTheGroupCantBeEdited() = runDesktopComposeUiTest(1024, 768) {
        sharedWithView(FilesyncSharingState(on = true, recipient = both, recipientFiles = emptyList(), stoppingAll = both.id))

        onNodeWithTag(FILESYNC_STOP_ALL_TAG).assertIsNotEnabled()
        onNodeWithText("Stopping…").assertIsDisplayed()
        onNodeWithText("Edit members").assertIsNotEnabled()
    }

    @Test
    fun whileSomeoneElseIsBeingStoppedThisOneWaitsWithoutLookingBusy() = runDesktopComposeUiTest(1024, 768) {
        sharedWithView(FilesyncSharingState(on = true, recipient = todd, recipientFiles = emptyList(), stoppingAll = both.id))

        onNodeWithTag(FILESYNC_STOP_ALL_TAG).assertIsNotEnabled()
        onNodeWithText("Stopping…").assertDoesNotExist()
    }

    @Test
    fun aShareWithThoseBeingStoppedWaitsAndOneWithSomeoneElseDoesNot() = runDesktopComposeUiTest(1024, 768) {
        var sharing by mutableStateOf(FilesyncSharingState(on = true, offered = FilesyncAccess.entries, recipients = listOf(both), stoppingAll = both.id))
        setContent { MaterialTheme { FilesyncShareWithSheet(sharing, SnackbarHostState(), onTurnOn = {}) {} } }
        onNodeWithText(both.name).performClick()
        onNodeWithTag(FILESYNC_SHARE_SEND_TAG).assertIsNotEnabled()

        sharing = sharing.copy(stoppingAll = todd.id)
        onNodeWithTag(FILESYNC_SHARE_SEND_TAG).assertIsEnabled()
    }

    @Test
    fun theSidebarListsOnlyThoseSomethingIsSharedWithNow() = runDesktopComposeUiTest(1024, 768) {
        val idle = FilesyncAudience.Group(Uuid.random(), "Hiking", listOf(OdinId("todd.example.com")))
        val sharing = FilesyncSharingState(on = true, recipients = listOf(both, idle), sharedWithNow = listOf(both))
        setContent { MaterialTheme { ProvidePeopleNames { Column { FilesyncRecipientsSidebar(sharing) {} } } } }
        onNodeWithText(both.name).assertIsDisplayed()
        onNodeWithText(idle.name).assertDoesNotExist()
    }

    @Test
    fun stopSharingWaitsWhileAShareIsBeingWrittenOrChanged() = runDesktopComposeUiTest(1024, 768) {
        var sharing by mutableStateOf(FilesyncSharingState(on = true, recipient = todd, recipientFiles = emptyList(), working = setOf(Uuid.random() to todd.id)))
        setContent { MaterialTheme { ProvidePeopleNames { FilesyncShareView(sharing, transfer = null, uploads = emptyList()) {} } } }
        onNodeWithTag(FILESYNC_STOP_ALL_TAG).assertIsNotEnabled()

        sharing = sharing.copy(working = emptySet(), sending = true)
        onNodeWithTag(FILESYNC_STOP_ALL_TAG).assertIsNotEnabled()

        sharing = sharing.copy(sending = false)
        onNodeWithTag(FILESYNC_STOP_ALL_TAG).assertIsEnabled()
    }

    @Test
    fun stoppingWithAPersonPromisesOnlyWhatIsSharedDirectlyAndNamesTheirGroups() = runDesktopComposeUiTest(1024, 768) {
        var sharing by mutableStateOf(FilesyncSharingState(on = true, recipient = todd, recipientFiles = emptyList()))
        setContent { MaterialTheme { ProvidePeopleNames { FilesyncShareView(sharing, transfer = null, uploads = emptyList()) {} } } }

        onNodeWithTag(FILESYNC_STOP_ALL_TAG).performClick()
        onNodeWithText("directly will no longer be shared", substring = true).assertIsDisplayed()
        onNodeWithText("still sees", substring = true).assertDoesNotExist()

        sharing = sharing.copy(sharedWithNow = listOf(both, todd))
        onNodeWithText("still sees what you share with Todd and Bishwa", substring = true).assertIsDisplayed()
    }

    @Test
    fun aMessageForTheScreenShowsInTheSheetOverIt() = runDesktopComposeUiTest(1024, 768) {
        val host = SnackbarHostState()
        val message = "Couldn't share with Todd."
        val sharing = FilesyncSharingState(on = true, offered = FilesyncAccess.entries, recipients = listOf(todd))
        var send by mutableStateOf(false)
        setContent {
            MaterialTheme {
                FilesyncShareWithSheet(sharing, host, onTurnOn = {}) {}
                LaunchedEffect(send) { if (send) host.showSnackbar(message) }
            }
        }
        waitForIdle()
        val before = onNodeWithTag(FILESYNC_SHARE_SEND_TAG).fetchSemanticsNode().boundsInRoot

        send = true
        waitUntilExactlyOneExists(hasText(message), timeoutMillis = 5_000)
        val shown = onNodeWithText(message).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val share = onNodeWithTag(FILESYNC_SHARE_SEND_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue(!shown.overlaps(share), "the message at $shown covers the Share button at $share")
        assertEquals(before, share, "the Share button moved when the message came")
        assertTheShareButtonIsWholeAndShown()
    }

    @Test
    fun aMessageShowsOnceInTheOpenSheetThenCarriesOnOnTheScreenAndEnds() = runDesktopComposeUiTest(1024, 768) {
        val host = SnackbarHostState()
        val message = "Couldn't share with Todd."
        var open by mutableStateOf(true)
        val sharing = FilesyncSharingState(on = true, offered = FilesyncAccess.entries, recipients = listOf(todd))
        setContent {
            MaterialTheme {
                ScreenSnackbarHost(host)
                if (open) FilesyncShareWithSheet(sharing, host, onTurnOn = {}) {}
                LaunchedEffect(Unit) { host.showSnackbar(message, duration = SnackbarDuration.Short) }
            }
        }
        waitUntilExactlyOneExists(hasText(message), timeoutMillis = 5_000)

        open = false
        waitUntilExactlyOneExists(hasText(message), timeoutMillis = 5_000)
        waitUntil(timeoutMillis = 10_000) { host.currentSnackbarData == null }

        open = true
        waitForIdle()
        onNodeWithText(message).assertDoesNotExist()
    }

    @Test
    fun grantPermissionInThePickerSaysItsLastPressOpenedNothing() = runDesktopComposeUiTest(1024, 768) {
        var presses = 0
        val sharing = FilesyncSharingState(on = true, offered = emptyList(), pageFailed = true)
        setContent { MaterialTheme { FilesyncShareWithSheet(sharing, SnackbarHostState(), onTurnOn = { presses++ }) {} } }

        onNodeWithTag(FILESYNC_PAGE_NOT_OPENED_TAG).performScrollTo().assertIsDisplayed()
        onNodeWithText("Grant permission").performScrollTo().performClick()
        assertEquals(1, presses)
    }
}
