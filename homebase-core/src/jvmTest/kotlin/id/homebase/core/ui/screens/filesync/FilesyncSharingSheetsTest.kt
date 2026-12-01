package id.homebase.core.ui.screens.filesync

import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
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
import id.homebase.chat.services.convo.contact.ConnectionCacheRepository
import id.homebase.chat.services.convo.contact.ConnectionService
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
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

// filesync_share_note's English text: the field below the list.
private const val NOTE_LABEL = "Message (optional)"

@OptIn(ExperimentalTestApi::class)
class FilesyncSharingSheetsTest {
    private val scope = CoroutineScope(SupervisorJob())
    private val http = HttpClient(MockEngine { respondError(HttpStatusCode.InternalServerError) })
    private val database = DatabaseManager({ newInMemoryJdbcDriver() })

    // rememberPeople injects the ConnectionService; a person's row its avatar's resolver and image loader.
    @BeforeTest
    fun koin() {
        val credentials = CredentialsManager()
        stopKoin()
        startKoin {
            modules(module {
                single { AvatarResolver(MutableStateFlow(emptyList())) }
                single { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
                single {
                    ConnectionService(
                        provider = ConnectionNetworkProvider(http, credentials),
                        eventBus = EventBus(),
                        scope = scope,
                        cache = ConnectionCacheRepository(database, credentials),
                    )
                }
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
        setContent { MaterialTheme { FilesyncShareWithSheet(sharing) {} } }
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
}
