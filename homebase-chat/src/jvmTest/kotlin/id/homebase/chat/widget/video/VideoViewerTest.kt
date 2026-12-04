package id.homebase.chat.widget.video

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.SecureByteArray
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.widget.AutoHideChrome
import id.homebase.chat.widget.FullScreenVideoTopBar
import id.homebase.chat.widget.VideoViewerLayout
import id.homebase.core.ui.theme.HomebaseTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class VideoViewerTest {

    @Test
    fun androidHidesTheChromeTwoSecondsAfterPlayStartsAndIosNever() {
        for (style in listOf(VideoControlsStyle.Android, VideoControlsStyle.Ios)) runDesktopComposeUiTest(390, 844) {
            var showUI by mutableStateOf(true)
            mainClock.autoAdvance = false
            setContent { AutoHideChrome(style, isPlaying = true, showUI = showUI, interactions = 0) { showUI = false } }
            mainClock.advanceTimeBy(1_900)
            assertEquals(true, showUI)
            mainClock.advanceTimeBy(200)
            assertEquals(style == VideoControlsStyle.Ios, showUI, "style ${style.remainingPrefix}")
        }
    }

    @Test
    fun theChromeHidesOnlyOnceSoARebufferDoesNotHideItAgain() = runDesktopComposeUiTest(390, 844) {
        var showUI by mutableStateOf(true)
        var playing by mutableStateOf(true)
        mainClock.autoAdvance = false
        var interactions by mutableStateOf(0)
        setContent { AutoHideChrome(VideoControlsStyle.Android, isPlaying = playing, showUI = showUI, interactions = interactions) { showUI = false } }
        mainClock.advanceTimeBy(1_500)
        interactions++
        mainClock.advanceTimeBy(1_500)
        assertEquals(true, showUI, "a tap on the chrome restarts the timer")
        mainClock.advanceTimeBy(600)
        assertEquals(false, showUI)
        showUI = true
        playing = false
        mainClock.advanceTimeBy(100)
        playing = true
        mainClock.advanceTimeBy(2_100)
        assertEquals(true, showUI)
    }

    @Test
    fun heldBarsWaitForTheFlightAndLeaveAtOnce() = runDesktopComposeUiTest(390, 844) {
        var held by mutableStateOf(true)
        setContent {
            val data = remember { data() }
            VideoViewerLayout(
                caption = data.caption,
                style = VideoControlsStyle.Android,
                playback = remember { VideoPlayback() },
                showUI = true,
                onToggleUI = {},
                downloadProgress = null,
                onShare = null,
                onForward = null,
                topBar = { FullScreenVideoTopBar(data.title, data.userDate, {}, {}, false, null, {}, emptyList(), it) },
                video = { Box(it) },
                barsHeld = held,
            )
        }
        onAllNodesWithContentDescription("Back").assertCountEquals(0)
        mainClock.autoAdvance = false
        held = false
        repeat(3) { mainClock.advanceTimeByFrame() }
        onAllNodesWithContentDescription("Back").assertCountEquals(1)
        // Still coming in when the next flight starts.
        held = true
        repeat(2) { mainClock.advanceTimeByFrame() }
        onAllNodesWithContentDescription("Back").assertCountEquals(0)
    }

    @Test
    fun aTapWhileTheBarsAreHeldDoesNotToggleThem() = runDesktopComposeUiTest(390, 844) {
        var held by mutableStateOf(true)
        var toggles = 0
        setContent {
            val data = remember { data() }
            VideoViewerLayout(
                caption = data.caption,
                style = VideoControlsStyle.Android,
                playback = remember { VideoPlayback() },
                showUI = true,
                onToggleUI = { toggles++ },
                downloadProgress = null,
                onShare = null,
                onForward = null,
                topBar = {},
                video = { Box(it.testTag("video")) },
                barsHeld = held,
            )
        }
        onNodeWithTag("video").performClick()
        waitForIdle()
        assertEquals(0, toggles)
        // Pressed while held, released after: still the flight's tap.
        onNodeWithTag("video").performTouchInput { down(center) }
        held = false
        waitForIdle()
        onNodeWithTag("video").performTouchInput { up() }
        waitForIdle()
        assertEquals(0, toggles)
        onNodeWithTag("video").performClick()
        waitForIdle()
        assertEquals(1, toggles)
    }

    @Test
    fun skipButtonsAppearOnlyOverThirtySecondsAndSkipFifteen() = runDesktopComposeUiTest(390, 844) {
        val playback = VideoPlayback()
        val seeks = mutableListOf<Long>()
        playback.attach(object : VideoPlaybackDriver {
            override fun play() {}
            override fun pause() {}
            override fun seekTo(positionMs: Long) { seeks += positionMs }
        })
        playback.publish(5_000, 30_000, isPlaying = true, isBuffering = false)
        setContent { HomebaseTheme(darkTheme = false) { VideoPlaybackControls(playback, VideoControlsStyle.Android) } }
        onAllNodesWithTag("videoSkipForward").assertCountEquals(0)

        playback.publish(5_000, 120_000, isPlaying = true, isBuffering = false)
        waitForIdle()
        onNodeWithTag("videoSkipForward").performClick()
        onNodeWithTag("videoSkipBack").performClick()
        assertEquals(listOf(20_000L, 5_000L), seeks)
    }

    private enum class Size(val width: Int, val height: Int) { Phone(390, 844), Wide(1280, 800) }

    private class Shot(
        val name: String,
        val durationMs: Long = 95_000,
        val positionMs: Long = 31_000,
        val showUI: Boolean = true,
        val buffering: Boolean = false,
        val error: Boolean = false,
    )

    private val shots = listOf(
        Shot("shown"),
        Shot("hidden", showUI = false),
        Shot("buffering", buffering = true),
        Shot("error", error = true),
        Shot("short", durationMs = 12_000, positionMs = 4_000),
        Shot("long", durationMs = 75 * 60_000L, positionMs = 61 * 60_000L),
        Shot("trimmed", durationMs = 4_000, positionMs = 1_500),
    )

    private val outDir = File("build/video-shots").apply { mkdirs() }

    private fun data() = FullScreenOverlay.VideoPlayerData(
        fileId = Uuid.random(),
        driveId = Uuid.random(),
        payloadKey = "v",
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        payload = PayloadDescriptor(key = "v", contentType = "video/mp4"),
        title = "Samwise Gamgee",
        userDate = Instant.fromEpochMilliseconds(1_764_000_000_000),
        caption = "Second breakfast",
    )

    @Test
    fun screenshotsEveryStateInBothStylesOnPhoneAndWideInLightAndDark() {
        var written = 0
        for (shot in shots) for (style in listOf(VideoControlsStyle.Android, VideoControlsStyle.Ios)) for (size in Size.entries) for (dark in listOf(false, true)) {
            runDesktopComposeUiTest(size.width, size.height) {
                val playback = VideoPlayback().apply { publish(shot.positionMs, shot.durationMs, isPlaying = true, isBuffering = shot.buffering) }
                setContent {
                    HomebaseTheme(darkTheme = dark, followsSystemTheme = false) {
                        val data = remember { data() }
                        VideoViewerLayout(
                            caption = data.caption,
                            style = style,
                            playback = playback,
                            showUI = shot.showUI,
                            onToggleUI = {},
                            downloadProgress = null,
                            onShare = {},
                            onForward = {},
                            topBar = { FullScreenVideoTopBar(data.title, data.userDate, {}, {}, false, null, {}, emptyList(), it) },
                            video = { modifier ->
                                Box(modifier, contentAlignment = Alignment.Center) {
                                    if (shot.error) {
                                        VideoErrorMessage("This video can't be played.")
                                    } else {
                                        Box(Modifier.matchParentSize().background(Color(0xFF3B5B4A)))
                                    }
                                }
                            },
                        )
                    }
                }
                waitForIdle()
                val image = onRoot().captureToImage().toAwtImage()
                val styleName = if (style == VideoControlsStyle.Ios) "ios" else "android"
                ImageIO.write(image, "png", File(outDir, "${shot.name}-$styleName-${size.name.lowercase()}-${if (dark) "dark" else "light"}.png"))
                written++
            }
        }
        assertEquals(shots.size * 2 * Size.entries.size * 2, written)
    }
}
