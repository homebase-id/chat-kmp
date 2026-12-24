package id.homebase.chat.widget

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.services.MessageAppData
import id.homebase.core.settings.UserPreferences
import id.homebase.core.settings.createSettings
import id.homebase.core.ui.theme.HomebaseTheme
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
class PressShrinkTest {
    @get:Rule
    val rule = createComposeRule()

    private val koin = koinApplication {
        modules(module {
            single { LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob())) }
            single { UserPreferences(createSettings(ApplicationProvider.getApplicationContext())) }
        })
    }

    private val message = MessageUiModel(
        id = Uuid.random(),
        globalTransitId = null,
        fileId = Uuid.random(),
        conversationId = Uuid.random(),
        content = "a message to press and hold",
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

    private val caption get() = rule.onNodeWithTag(ChatBubbleTestTags.CAPTION, useUnmergedTree = true)
    private fun captionWidth() = caption.fetchSemanticsNode().boundsInRoot.width

    private fun showBubble() {
        rule.setContent {
            KoinIsolatedContext(koin) {
                HomebaseTheme(darkTheme = false) {
                    CompositionLocalProvider(LocalCurrentOdinId provides "me.example.com") {
                        Box(Modifier.width(400.dp)) {
                            ReceivedMessageBubble(
                                message = message,
                                userDefaultReactions = persistentListOf(),
                                decryptedFiles = persistentMapOf(),
                                onMessageInfo = {},
                                onDelete = {},
                                onMarkAsRead = {},
                                onMediaClick = {},
                                onClickMessageId = {},
                                onClickReply = {},
                                downloadingFiles = emptySet(),
                            )
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
    }

    @Test
    fun holdingABubbleShrinksItAfterTheDelayAndReleaseRestoresIt() {
        showBubble()
        val full = captionWidth()
        caption.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(PRESS_SHRINK_DELAY_MS - 20)
        assertEquals(full, captionWidth(), 0.5f)
        rule.mainClock.advanceTimeBy(300)
        assertTrue(captionWidth() < full * 0.96f)
        caption.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(500)
        assertEquals(full, captionWidth(), 0.5f)
    }

    @Test
    fun movingPastTouchSlopRestoresTheBubble() {
        showBubble()
        val full = captionWidth()
        caption.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(250)
        assertTrue(captionWidth() < full)
        caption.performTouchInput { moveBy(Offset(0f, 100f)) }
        rule.mainClock.advanceTimeBy(500)
        assertEquals(full, captionWidth(), 0.5f)
        caption.performTouchInput { up() }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun tapAndLongPressUnderTheShrinkStillFire() {
        var taps = 0
        var longPresses = 0
        rule.setContent {
            val scale = remember { Animatable(1f) }
            Box(
                Modifier.shrinkWhilePressed(scale, enabled = true)
                    .size(100.dp)
                    .testTag("target")
                    .combinedClickable(onClick = { taps++ }, onLongClick = { longPresses++ }),
            )
        }
        rule.onNodeWithTag("target").performTouchInput { click(center) }
        rule.waitForIdle()
        rule.onNodeWithTag("target").performTouchInput { longClick(center) }
        rule.waitForIdle()
        assertEquals(1, taps)
        assertEquals(1, longPresses)
    }
}
