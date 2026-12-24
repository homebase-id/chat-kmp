package id.homebase.chat.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.services.MessageAppData
import id.homebase.core.ui.theme.HomebaseTheme
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Instant
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LinkLongPressTest {
    @get:Rule
    val rule = createComposeRule()

    private val opened = mutableListOf<String>()
    private var longPresses = 0
    private var doubleTaps = 0

    private val uriHandler = object : UriHandler {
        override fun openUri(uri: String) {
            opened += uri
        }
    }

    private val koin = koinApplication {
        modules(module {
            single { LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob())) }
        })
    }

    private val linkPreview = PayloadDescriptor(
        key = ChatProtocol.PAYLOAD_KEY_LINKS,
        contentType = "application/json",
        iv = Base64Bytes(ByteArray(16)),
        descriptorContent = """[{"url":"https://example.com/page","hasImage":false,"imageWidth":null,"imageHeight":null,"title":"Example page title"}]""",
    )

    private fun message(content: String, vararg payloads: PayloadDescriptor) = MessageUiModel(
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
        payloads = persistentListOf(*payloads),
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        versionTag = Uuid.random(),
        isPendingSend = false,
        hasMore = false,
    )

    private fun showBubble(content: String, vararg payloads: PayloadDescriptor) {
        rule.setContent {
            KoinIsolatedContext(koin) {
                HomebaseTheme(darkTheme = false) {
                    CompositionLocalProvider(
                        LocalCurrentOdinId provides "me.example.com",
                        LocalUriHandler provides uriHandler,
                    ) {
                        Box(Modifier.width(400.dp)) {
                            MessageBubbleRaw(
                                message = message(content, *payloads),
                                decryptedFiles = persistentMapOf(),
                                sentByYou = false,
                                onLongClick = { longPresses++ },
                                onDoubleClick = { doubleTaps++ },
                                onMediaClick = {},
                                onClickMessageId = {},
                                onClickReply = {},
                                sharedTransitionScope = null,
                                animatedVisibilityScope = null,
                                downloadingFiles = emptySet(),
                            )
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun longPressOnALinkOpensTheMessageMenuAndNotTheLink() {
        showBubble("https://example.com/page")
        rule.onNodeWithTag(ChatBubbleTestTags.CAPTION, useUnmergedTree = true).performTouchInput { longClick(center) }
        rule.waitForIdle()
        assertEquals(1, longPresses)
        assertEquals(emptyList<String>(), opened)
    }

    @Test
    fun longPressOnALinkInsideABlockBodyOpensTheMessageMenu() {
        showBubble("- [example link text here](https://example.com/page)")
        val link = rule.onNodeWithText("example link text here", useUnmergedTree = true)
        link.performTouchInput { click(center) }
        rule.waitForIdle()
        assertEquals(listOf("https://example.com/page"), opened)
        link.performTouchInput { longClick(center) }
        rule.waitForIdle()
        assertEquals(1, longPresses)
        assertEquals(1, opened.size)
    }

    @Test
    fun longPressOnALinkPreviewCardOpensTheMessageMenuAndTapStillOpensTheLink() {
        showBubble("https://example.com/page", linkPreview)
        val card = rule.onNodeWithText("Example page title", useUnmergedTree = true)
        card.performTouchInput { longClick(center) }
        rule.waitForIdle()
        assertEquals(1, longPresses)
        assertEquals(emptyList<String>(), opened)
        card.performTouchInput { click(center) }
        rule.waitForIdle()
        assertEquals(listOf("https://example.com/page"), opened)
    }

    @Test
    fun tapOnALinkStillOpensIt() {
        showBubble("https://example.com/page")
        rule.onNodeWithTag(ChatBubbleTestTags.CAPTION, useUnmergedTree = true).performTouchInput { click(center) }
        rule.waitForIdle()
        assertEquals(listOf("https://example.com/page"), opened)
        assertEquals(0, longPresses)
    }

    @Test
    fun longPressOnPlainTextStillOpensTheMessageMenuOnce() {
        showBubble("plain words without a link")
        rule.onNodeWithTag(ChatBubbleTestTags.CAPTION, useUnmergedTree = true).performTouchInput { longClick(center) }
        rule.waitForIdle()
        assertEquals(1, longPresses)
    }

    @Test
    fun doubleTapOnPlainTextStillReacts() {
        showBubble("plain words without a link")
        rule.onNodeWithTag(ChatBubbleTestTags.CAPTION, useUnmergedTree = true).performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        assertEquals(1, doubleTaps)
        assertEquals(0, longPresses)
    }
}
