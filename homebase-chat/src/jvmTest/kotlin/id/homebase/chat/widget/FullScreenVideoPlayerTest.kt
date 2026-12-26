package id.homebase.chat.widget

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.v2.runComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.Base64Bytes
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.services.LocalAttachmentContext
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.widget.video.VideoControlsStyle
import id.homebase.chat.widget.video.nativeBackendAvailable
import id.homebase.chat.widget.video.vlcAvailable
import id.homebase.core.ui.theme.HomebaseTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class FullScreenVideoPlayerTest {

    private val videoFile = File.createTempFile("trimmed", ".mp4").also { it.deleteOnExit() }
    private val messageId = Uuid.random()
    private val store = LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob()))
    private val koin = koinApplication {
        modules(module {
            single { store }
            single { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
        })
    }

    private fun data(key: String) = FullScreenOverlay.VideoPlayerData(
        fileId = Uuid.random(),
        driveId = Uuid.random(),
        payloadKey = key,
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        payload = PayloadDescriptor(key = key, contentType = "video/mp4"),
        localFilePath = videoFile.absolutePath,
        uploadMessageId = messageId,
    )

    private fun pngBytes(): ByteArray = ByteArrayOutputStream().also {
        ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB), "png", it)
    }.toByteArray()

    private fun putVideo(key: String, trimmed: Boolean) = store.put(
        messageId,
        key,
        LocalAttachmentContext.Video(
            thumbnailBytes = pngBytes(),
            localFilePath = videoFile.absolutePath,
            aspectRatio = 1.78f,
            trimStartMs = if (trimmed) 1_000L else null,
            trimEndMs = if (trimmed) 5_000L else null,
            durationMs = 10_000L,
        ),
    )

    private fun remote(isEncrypted: Boolean, payloadIv: ByteArray?) = FullScreenOverlay.VideoPlayerData(
        fileId = Uuid.random(),
        driveId = Uuid.random(),
        payloadKey = "v",
        keyHeader = KeyHeader(iv = ByteArray(16) { 9 }, aesKey = SecureByteArray(ByteArray(16) { 7 })),
        payload = PayloadDescriptor(key = "v", contentType = "video/mp4", iv = payloadIv?.let { Base64Bytes(it) }),
        isEncrypted = isEncrypted,
    )

    @Test
    fun theStillIsDecryptedWithThePayloadsOwnIvAndTheFilesKey() {
        val still = remote(isEncrypted = true, payloadIv = ByteArray(16) { 3 }).stillImageData()!!
        assertTrue(still.isEncrypted)
        assertContentEquals(ByteArray(16) { 3 }, still.keyHeader.iv)
        assertContentEquals(ByteArray(16) { 7 }, still.keyHeader.aesKey.toByteArray())
    }

    @Test
    fun anEncryptedPayloadWithoutAnIvHasNoStillYet() {
        assertNull(remote(isEncrypted = true, payloadIv = null).stillImageData())
    }

    @Test
    fun aPublicPostsStillIsPlaintextEvenWithAnIv() {
        assertFalse(remote(isEncrypted = false, payloadIv = ByteArray(16) { 3 }).stillImageData()!!.isEncrypted)
        assertFalse(remote(isEncrypted = false, payloadIv = null).stillImageData()!!.isEncrypted)
    }

    @Test
    fun aJustSentVideoShowsItsOwnThumbnailUntilItPlays() = runComposeUiTest {
        putVideo("v2", trimmed = false)
        // The player picks its backend off the main thread: without frames advancing, it has drawn nothing yet.
        mainClock.autoAdvance = false
        setContent {
            KoinIsolatedContext(koin) {
                HomebaseTheme(darkTheme = false) {
                    FullScreenVideoPlayer(data = data("v2"), onDismiss = {}, style = VideoControlsStyle.Android)
                }
            }
        }
        onNodeWithContentDescription("Video thumbnail").assertExists()
    }

    @Test
    fun aJustSentVideoThatCantPlayDropsItsThumbnailAndSaysWhy() = withNoPlayer {
        runComposeUiTest {
                putVideo("v3", trimmed = false)
                setContent {
                    KoinIsolatedContext(koin) {
                        HomebaseTheme(darkTheme = false) {
                            FullScreenVideoPlayer(data = data("v3"), onDismiss = {}, style = VideoControlsStyle.Android)
                        }
                    }
                }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("videoError").fetchSemanticsNodes().isNotEmpty() }
                onAllNodesWithContentDescription("Video thumbnail").assertCountEquals(0)
        }
    }

    @Test
    // With no player, as on CI, so it runs the same everywhere; clicks by action, as the failure's message covers the middle.
    fun trimmedLocalVideo_tapPauses_playButtonResumes() = withNoPlayer { runComposeUiTest {
        putVideo("v1", trimmed = true)
        setContent {
            KoinIsolatedContext(koin) {
                HomebaseTheme(darkTheme = false) {
                    // Web's path: the browser's <video> has no app controls, so a tap shows the poster.
                    FullScreenVideoPlayer(data = data("v1"), onDismiss = {}, style = null)
                }
            }
        }
        onAllNodesWithTag("fullScreenVideoPlay").assertCountEquals(0)
        onAllNodesWithTag("fullScreenVideoPoster", useUnmergedTree = true).assertCountEquals(0)

        onNodeWithTag("fullScreenVideoTap").performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithTag("fullScreenVideoPlay").assertExists()
        onNodeWithTag("fullScreenVideoPoster", useUnmergedTree = true).assertExists()

        onNodeWithTag("fullScreenVideoPlay").performSemanticsAction(SemanticsActions.OnClick)
        onAllNodesWithTag("fullScreenVideoPlay").assertCountEquals(0)
        onAllNodesWithTag("fullScreenVideoPoster", useUnmergedTree = true).assertCountEquals(0)
    } }
}

/** As on CI: a player's failure stands for the player, and brings the bars in. */
internal fun withNoPlayer(test: () -> Unit) {
    val native = nativeBackendAvailable
    val vlc = vlcAvailable
    nativeBackendAvailable = { false }
    vlcAvailable = { false }
    try {
        test()
    } finally {
        nativeBackendAvailable = native
        vlcAvailable = vlc
    }
}
