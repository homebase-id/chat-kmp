package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import com.russhwolf.settings.PreferencesSettings
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.video.VideoPreloadService
import id.homebase.api.video.VideoPreloader
import id.homebase.api.video.videoAccess
import id.homebase.chat.conversationlist.ConversationListUiAction
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.conversationlist.MessageListContentModel
import id.homebase.chat.conversationlist.MessageListUiState
import id.homebase.chat.conversationlist.mediaDownloadHandler
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatMessageActionServiceTestFixture
import id.homebase.chat.services.LocalAttachmentContext
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.viewonce.ViewOnceFakeServer
import id.homebase.core.settings.UserPreferences
import id.homebase.core.ui.theme.HomebaseTheme
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.prefs.Preferences
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/** A message with more videos than its bubble has tiles: from a tap on a tile to the video on screen. */
@OptIn(ExperimentalTestApi::class, ExperimentalSharedTransitionApi::class)
class SeveralVideosTest {

    private val thumbnail = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(16, 9, BufferedImage.TYPE_INT_RGB), "png", it) }.toByteArray()
    private val videoFile = File.createTempFile("video", ".mp4").also { it.deleteOnExit() }
    private val store = LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob()))
    private val koin = koinApplication {
        modules(module {
            single { store }
            single { AvatarResolver(MutableStateFlow(emptyList())) }
            single { UserPreferences(PreferencesSettings(Preferences.userRoot().node("/id/homebase/test"))) }
            single { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
            // For a video that isn't on this device; it has none, so playing it fails.
            single { runBlocking { ViewOnceFakeServer().start() } }
            single { get<ViewOnceFakeServer>().homebaseImageLoader }
            single { get<ViewOnceFakeServer>().payloadReader }
            single<FileOperationsProvider> { get<ViewOnceFakeServer>().fileOps }
            single { VideoPreloader({ get<PayloadReader>().videoAccess(it.location) }, get()) }
            single { VideoPreloadService(get()) }
        })
    }

    // Played from a file here, so no page needs a server.
    private fun message(vararg contentTypes: String) = MessageUiModel(
        id = Uuid.random(), globalTransitId = null, fileId = Uuid.random(), conversationId = Uuid.random(), content = "",
        userDate = Instant.fromEpochMilliseconds(0), modified = null, created = Instant.fromEpochMilliseconds(0),
        originalAuthor = OdinId("sam.example.com"), sender = OdinId("sam.example.com"), displayName = "Sam",
        messageAppData = MessageAppData(), reactionPreview = null, previewThumbnail = null,
        payloads = contentTypes.mapIndexed { i, type -> PayloadDescriptor(key = "media${i + 1}", contentType = type, iv = Base64Bytes(ByteArray(16))) }.toPersistentList(),
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        versionTag = Uuid.random(), isPendingSend = false, hasMore = false,
    ).also { message ->
        message.payloads!!.filter { it.contentType == "video/mp4" }.forEach {
            store.put(message.id, it.key, LocalAttachmentContext.Video(thumbnailBytes = thumbnail, localFilePath = videoFile.absolutePath, aspectRatio = 1.78f))
        }
    }

    /** What the real handler opens for a tap on [key]. */
    private fun opened(message: MessageUiModel, key: String): FullScreenOverlay.MediaViewer {
        val messages = MutableStateFlow(MessageListUiState())
        runTest {
            ChatMessageActionServiceTestFixture().use { fixture ->
                mediaDownloadHandler(this, fixture, messages, localStore = store)
                    .handleMediaClicked(ConversationListUiAction.MediaClicked(message, key))
                runCurrent()
            }
        }
        return assertNotNull(messages.value.fullScreenOverlay as? FullScreenOverlay.MediaViewer)
    }

    private var shared: String? = null
    private var replied: String? = null
    private var saved: String? = null
    private val asked = mutableListOf<String>()

    private fun ComposeUiTest.show(message: MessageUiModel, overlay: FullScreenOverlay.MediaViewer, isLoaded: Boolean = true) {
        val state = MessageListUiState(messages = if (isLoaded) persistentListOf(MessageListContentModel.Message(message)) else persistentListOf(), fullScreenOverlay = overlay)
        setContent {
            KoinIsolatedContext(koin) {
                HomebaseTheme(darkTheme = true) {
                    SharedTransitionLayout {
                        AnimatedVisibility(visible = true) {
                            ChatMediaViewer(
                                data = overlay, uiState = state, vaultActive = false,
                                onUiAction = {
                                    if (it is ConversationListUiAction.ShareMedia) shared = it.payloadKey
                                    if (it is ConversationListUiAction.ReplyToMessage) replied = it.payloadKey
                                    if (it is ConversationListUiAction.DownloadVideoMedia) saved = it.payloadKey
                                    if (it is ConversationListUiAction.CloseFullScreenOverlay) asked += "close"
                                    if (it is ConversationListUiAction.DeleteMessage) asked += "delete"
                                },
                                sharedTransitionScope = this@SharedTransitionLayout, animatedVisibilityScope = this,
                            )
                        }
                    }
                }
            }
        }
        waitForIdle()
    }

    /** The video Share would send: the one on screen. Null when that's no video. */
    private fun ComposeUiTest.onScreen(): String? {
        shared = null
        waitForIdle()
        if (onAllNodesWithTag("videoShare").fetchSemanticsNodes().isEmpty()) onRoot().performTouchInput { click() }
        waitForIdle()
        if (onAllNodesWithTag("videoShare").fetchSemanticsNodes().isEmpty()) return null
        onNodeWithTag("videoShare").performClick()
        return shared
    }

    @Test
    fun aTapOnTheFourthTileOpensTheFourthVideo() {
        val message = message(*Array(6) { "video/mp4" })
        var tapped: String? = null
        runDesktopComposeUiTest(390, 844) {
            setContent {
                KoinIsolatedContext(koin) {
                    HomebaseTheme(darkTheme = true) {
                        Box(Modifier.fillMaxSize()) {
                            MediaGallery(
                                payloads = message.payloads!!, fileId = message.fileId, driveId = Uuid.random(), keyHeader = message.keyHeader,
                                onMediaClick = { tapped = it.key }, sharedTransitionScope = null, animatedVisibilityScope = null,
                                messageId = message.id, downloadingFiles = emptySet(), isUploading = true,
                            )
                        }
                    }
                }
            }
            onNodeWithText("+2").performTouchInput { click() }
            waitForIdle()
        }
        assertEquals("media4", tapped)
    }

    @Test
    fun theVideosBehindTheFourthTileAreASwipeAway() = withNoPlayer {
        val message = message(*Array(6) { "video/mp4" })
        val overlay = opened(message, "media4")
        runDesktopComposeUiTest(390, 844) {
            show(message, overlay)
            assertEquals("media4", onScreen())
            onRoot().performTouchInput { swipeLeft() }
            assertEquals("media5", onScreen())
            onRoot().performTouchInput { swipeLeft() }
            assertEquals("media6", onScreen())

            // Reply and Delete are there as on a photo.
            onNodeWithContentDescription("Reply").performClick()
            assertEquals("media6", replied)
            asked.clear()
            onNodeWithContentDescription("Conversation options").performClick()
            onNodeWithText("Delete").performClick()
            assertEquals(listOf("close", "delete"), asked, "the dialog isn't behind the browser's video")
        }
    }

    // As sent: with the type of the page's own picture.
    private val link = PayloadDescriptor(key = ChatProtocol.PAYLOAD_KEY_LINKS, contentType = "image/jpeg", iv = Base64Bytes(ByteArray(16)))

    @Test
    fun aLongTextAndALinksPreviewAreNoPages() {
        val videos = message("video/mp4", "video/mp4")
        val message = videos.copy(
            payloads = (listOf(PayloadDescriptor(key = ChatProtocol.DefaultPayloadKey, contentType = "application/json")) + videos.payloads!! +
                link).toPersistentList(),
        )
        assertEquals(listOf("media1", "media2"), (opened(message, "media2") as FullScreenOverlay.ViewMessageData).payloads.map { it.key })
    }

    @Test
    fun aVideoAloneOpensInItsPlayerAlsoBesideALink() {
        val alone = message("video/mp4")
        assertEquals("media1", (opened(alone, "media1") as FullScreenOverlay.VideoPlayerData).payloadKey)
        val withLink = alone.copy(payloads = (alone.payloads!! + link).toPersistentList())
        assertEquals("media1", (opened(withLink, "media1") as FullScreenOverlay.VideoPlayerData).payloadKey)
    }

    /** Opened from a reply, say: the message isn't among the loaded ones. */
    @Test
    fun aVideoOfAMessageThatIsntLoadedCanBeSavedButNotDeleted() = withNoPlayer {
        val message = message("video/mp4", "video/mp4")
        store.remove(message.id)
        val overlay = opened(message, "media2")
        runDesktopComposeUiTest(390, 844) {
            show(message, overlay, isLoaded = false)
            onNodeWithContentDescription("Conversation options").performClick()
            onAllNodesWithText("Delete").assertCountEquals(0)
            onNodeWithText("Save").performClick()
            assertEquals("media2", saved)
        }
    }

    @Test
    fun theArrowKeysStillPageAfterAClickOnTheStripAndTheStripKeepsItsOwnDrag() = withNoPlayer {
        val message = message(*Array(12) { "video/mp4" })
        val overlay = opened(message, "media1")
        runDesktopComposeUiTest(390, 844) {
            show(message, overlay)
            assertEquals("media1", onScreen())
            onAllNodesWithContentDescription("Image attachment")[2].performMouseInput { click() }
            waitForIdle()
            onRoot().performKeyInput { pressKey(Key.DirectionRight) }
            waitForIdle()
            assertEquals("media4", onScreen())

            repeat(5) { onAllNodesWithContentDescription("Image attachment")[1].performTouchInput { swipe(center, center - Offset(600f, 0f), 100) } }
            waitForIdle()
            assertEquals("media4", onScreen())
        }
    }

    @Test
    fun aVideoAfterAPhotoPlaysWhenSwipedTo() = withNoPlayer {
        val message = message("image/jpeg", "video/mp4")
        val overlay = opened(message, "media1")
        runDesktopComposeUiTest(390, 844) {
            show(message, overlay)
            onRoot().performTouchInput { swipeLeft() }
            assertEquals("media2", onScreen())
        }
    }

    @Test
    fun aPublicPostsVideoIsReadAsPlaintextEvenWithAnIv() {
        val overlay = opened(message("video/mp4", "video/mp4"), "media1") as FullScreenOverlay.ViewMessageData
        val video = overlay.payloads.first()
        assertEquals(KeyHeader.empty(), overlay.copy(isEncrypted = false).videoPlayer(video, local = null)?.keyHeader)
        assertContentEquals(video.iv?.bytes, overlay.videoPlayer(video, local = null)?.keyHeader?.iv)
        assertNull(overlay.videoPlayer(video.copy(iv = null), local = null), "not uploaded yet")
    }
}
