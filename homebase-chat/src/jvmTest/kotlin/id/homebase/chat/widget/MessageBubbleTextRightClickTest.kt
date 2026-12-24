package id.homebase.chat.widget

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.animation.core.updateTransition
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.navigationevent.NavigationEventInput
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import com.russhwolf.settings.PreferencesSettings
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.services.MessageAppData
import id.homebase.core.settings.UserPreferences
import id.homebase.core.ui.theme.HomebaseTheme
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.util.prefs.Preferences
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class, ExperimentalFoundationApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class MessageBubbleTextRightClickTest {

    private val koin = koinApplication {
        modules(module {
            single { AvatarResolver(MutableStateFlow(emptyList())) }
            single { UserPreferences(PreferencesSettings(Preferences.userRoot().node("/id/homebase/test"))) }
            single { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
            single { LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob())) }
        })
    }

    private val copiedText = mutableListOf<String>()

    private var newContextMenuWas = false

    // The desktop and web apps turn it on at start-up.
    @BeforeTest fun enableNewContextMenu() {
        newContextMenuWas = ComposeFoundationFlags.isNewContextMenuEnabled
        ComposeFoundationFlags.isNewContextMenuEnabled = true
    }

    @AfterTest fun restoreContextMenuFlag() {
        ComposeFoundationFlags.isNewContextMenuEnabled = newContextMenuWas
    }

    private fun message(content: String) = MessageUiModel(
        id = Uuid.random(),
        globalTransitId = null,
        fileId = Uuid.random(),
        conversationId = Uuid.random(),
        content = content,
        userDate = Instant.fromEpochMilliseconds(0),
        modified = null,
        created = Instant.fromEpochMilliseconds(0),
        originalAuthor = OdinId("alice.example.com"),
        sender = OdinId("alice.example.com"),
        displayName = "Alice",
        messageAppData = MessageAppData(),
        reactionPreview = null,
        previewThumbnail = null,
        payloads = persistentListOf(),
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        versionTag = Uuid.random(),
        isPendingSend = false,
        hasMore = false,
    )

    private var screenBacks = 0

    private val back = object : NavigationEventInput() {
        fun press() = dispatchOnBackCompleted()
    }

    private fun ComposeUiTest.show(content: String) = setContent {
        @Suppress("DEPRECATION")
        val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
        DisposableEffect(dispatcher) {
            dispatcher.addInput(back)
            onDispose { dispatcher.removeInput(back) }
        }
        @Suppress("DEPRECATION")
        androidx.compose.ui.backhandler.BackHandler { screenBacks++ }
        KoinIsolatedContext(koin) {
            HomebaseTheme(darkTheme = false) {
                CompositionLocalProvider(LocalCurrentOdinId provides "me.example.com") {
                    Box(Modifier.width(400.dp)) {
                        ReceivedMessageBubble(
                            message = message(content),
                            userDefaultReactions = persistentListOf(),
                            decryptedFiles = persistentMapOf(),
                            onMessageInfo = {},
                            onReply = {},
                            onAddReaction = { _, _ -> },
                            onDelete = {},
                            onMarkAsRead = {},
                            onMediaClick = {},
                            onClickMessageId = {},
                            onClickReply = {},
                            downloadingFiles = emptySet(),
                            onCopyText = { copiedText += it },
                        )
                    }
                }
            }
        }
    }

    @Test
    fun rightClickOnALinkOpensTheMessageMenuWithCopyLink() = runComposeUiTest {
        show("[1925](https://meet.example.com/1925)")
        onNodeWithTag(ChatBubbleTestTags.CAPTION).performMouseInput { rightClick(center) }
        onNodeWithText("Select all").assertDoesNotExist()
        onNodeWithText("Reply").assertExists()
        onNodeWithText("React").assertExists()
        onNodeWithText("Copy").assertExists()
        onNodeWithText("Copy link").performClick()
        assertEquals(listOf("https://meet.example.com/1925"), copiedText)
    }

    @Test
    fun copyLinkTakesTheLinkUnderThePointer() = runComposeUiTest {
        show("[first](https://a.example.com) and [second](https://b.example.com)")
        onNodeWithTag(ChatBubbleTestTags.CAPTION).performMouseInput { rightClick(percentOffset(0.9f, 0.5f)) }
        onNodeWithText("Copy link").performClick()
        assertEquals(listOf("https://b.example.com"), copiedText)
    }

    @Test
    fun copyWithNothingSelectedCopiesTheWholeMessage() = runComposeUiTest {
        show("hello world")
        onNodeWithTag(ChatBubbleTestTags.CAPTION).performMouseInput { rightClick(center) }
        onNodeWithText("Copy link").assertDoesNotExist()
        onNodeWithText("Copy").performClick()
        assertEquals(listOf("hello world"), copiedText)
    }

    // The desktop window turns Esc into this back event.
    @Test
    fun backClosesTheMessageMenuAndStaysInTheChat() = runComposeUiTest {
        show("hello world")
        onNodeWithTag(ChatBubbleTestTags.CAPTION).performMouseInput { rightClick(center) }
        waitForIdle()
        runOnIdle { back.press() }
        waitForIdle()
        onNodeWithText("Copy").assertDoesNotExist()
        assertEquals(0, screenBacks)
    }

    @Test
    fun backClosesTheReactionBar() = runComposeUiTest {
        show("hello world")
        onNodeWithTag(ChatBubbleTestTags.CAPTION).performMouseInput { rightClick(center) }
        onNodeWithText("React").performClick()
        waitForIdle()
        onNodeWithTag("emoji_options_button").assertExists()
        runOnIdle { back.press() }
        waitForIdle()
        onNodeWithTag("emoji_options_button").assertDoesNotExist()
        assertEquals(0, screenBacks)
    }

    @Test
    fun backClosesTheTouchReactionBar() = runComposeUiTest {
        var mode by mutableStateOf(MessagePopupMode.Reaction)
        setContent {
            @Suppress("DEPRECATION")
            val dispatcher = LocalNavigationEventDispatcherOwner.current!!.navigationEventDispatcher
            DisposableEffect(dispatcher) {
                dispatcher.addInput(back)
                onDispose { dispatcher.removeInput(back) }
            }
            @Suppress("DEPRECATION")
            androidx.compose.ui.backhandler.BackHandler { screenBacks++ }
            KoinIsolatedContext(koin) {
                HomebaseTheme(darkTheme = false) {
                    val transition = updateTransition(mode, label = "test")
                    if (transition.shownMode == MessagePopupMode.Reaction) {
                        BubbleReactionPopup(
                            transition = transition,
                            message = message("hello"),
                            userDefaultReactions = persistentListOf(),
                            alignToBubbleEnd = true,
                            dismissMenu = { mode = MessagePopupMode.None },
                            onSelectEmoji = {},
                            onShowAllEmojis = {},
                        )
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { back.press() }
        waitForIdle()
        assertEquals(MessagePopupMode.None, mode)
        assertEquals(0, screenBacks)
    }
}
