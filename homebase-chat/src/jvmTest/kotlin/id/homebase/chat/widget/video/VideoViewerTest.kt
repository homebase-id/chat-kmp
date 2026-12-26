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
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.SecureByteArray
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.widget.ChromeWhenStopped
import id.homebase.chat.widget.FullScreenVideoTopBar
import id.homebase.chat.widget.VideoViewerLayout
import id.homebase.chat.widget.clearOfBars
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
    fun playbackStoppingOnItsOwnBringsTheChromeBack() = runDesktopComposeUiTest(390, 844) {
        var showUI by mutableStateOf(false)
        var playing by mutableStateOf(false)
        mainClock.autoAdvance = false
        setContent { ChromeWhenStopped(playing, failed = false, busy = false) { showUI = true } }
        mainClock.advanceTimeBy(5_000)
        assertEquals(false, showUI, "loading, before it ever played: the chrome stays hidden")
        playing = true
        mainClock.advanceTimeBy(32)
        assertEquals(false, showUI)
        playing = false
        mainClock.advanceTimeBy(32)
        assertEquals(true, showUI)
    }

    @Test
    fun aRebufferDoesNotBringTheChromeBack() = runDesktopComposeUiTest(390, 844) {
        var showUI by mutableStateOf(false)
        val playback = VideoPlayback()
        mainClock.autoAdvance = false
        setContent { ChromeWhenStopped(playback.isPlaying, failed = false, busy = false) { showUI = true } }
        playback.publish(1_000, 60_000, isPlaying = true, isBuffering = false)
        mainClock.advanceTimeBy(32)
        playback.publish(1_000, 60_000, isPlaying = true, isBuffering = true)
        mainClock.advanceTimeBy(2_000)
        playback.publish(1_200, 60_000, isPlaying = true, isBuffering = false)
        mainClock.advanceTimeBy(32)
        assertEquals(false, showUI)
    }

    @Test
    fun aFailureBringsTheChromeBackEvenAfterASaveShowedIt() = runDesktopComposeUiTest(390, 844) {
        var showUI by mutableStateOf(false)
        var busy by mutableStateOf(false)
        var failed by mutableStateOf(false)
        mainClock.autoAdvance = false
        setContent { ChromeWhenStopped(playing = true, failed = failed, busy = busy) { showUI = true } }
        busy = true
        mainClock.advanceTimeBy(32)
        assertEquals(true, showUI, "a save starting shows its progress")
        showUI = false
        failed = true
        mainClock.advanceTimeBy(32)
        assertEquals(true, showUI)
    }

    private fun ComposeUiTest.showLayout(
        playback: VideoPlayback,
        showUI: Boolean = false,
        style: VideoControlsStyle? = VideoControlsStyle.Android,
        barsWait: () -> Boolean = { false },
        downloadProgress: () -> Float?,
    ) {
        mainClock.autoAdvance = false
        setContent {
            HomebaseTheme(darkTheme = false) {
                VideoViewerLayout(
                    caption = "", style = style, playback = playback, showUI = showUI, onToggleUI = {},
                    downloadProgress = downloadProgress(), onShare = null, onForward = null,
                    topBar = { Box(it.testTag("topBar")) }, video = { Box(it) }, barsWait = barsWait(),
                )
            }
        }
    }

    @Test
    fun theBarsAndTransportWaitWhileTheStillFliesAndGoAtOnceWhenItFliesBack() = runDesktopComposeUiTest(390, 844) {
        var flying by mutableStateOf(true)
        fun chrome(count: Int) = listOf("topBar", "videoPlayPause", "videoScrubber").forEach { onAllNodesWithTag(it).assertCountEquals(count) }
        showLayout(VideoPlayback().apply { publish(0, 60_000, isPlaying = false, isBuffering = false) }, showUI = true, barsWait = { flying }) { null }
        mainClock.advanceTimeBy(1_000)
        chrome(0)
        flying = false
        mainClock.advanceTimeBy(1_000)
        chrome(1)
        flying = true
        mainClock.advanceTimeByFrame()
        chrome(0)
    }

    @Test
    fun aTapWhileTheStillFliesTogglesNothing() = runDesktopComposeUiTest(390, 844) {
        var flying by mutableStateOf(true)
        var toggles = 0
        mainClock.autoAdvance = false
        setContent {
            HomebaseTheme(darkTheme = false) {
                VideoViewerLayout(
                    caption = "", style = VideoControlsStyle.Android, playback = VideoPlayback(), showUI = false, onToggleUI = { toggles++ },
                    downloadProgress = null, onShare = null, onForward = null, topBar = {}, video = { Box(it.testTag("video")) }, barsWait = flying,
                )
            }
        }
        mainClock.advanceTimeBy(100)
        onNodeWithTag("video").performClick()
        mainClock.advanceTimeBy(600)
        assertEquals(0, toggles)
        flying = false
        mainClock.advanceTimeBy(100)
        onNodeWithTag("video").performClick()
        mainClock.advanceTimeBy(600)
        assertEquals(1, toggles)
    }

    @Test
    fun aTapThenTheMiddleButtonPausesAndASwipeIsNoTap() = runDesktopComposeUiTest(390, 844) {
        var showUI by mutableStateOf(false)
        val asked = mutableListOf<String>()
        val playback = VideoPlayback().apply {
            attach(object : VideoPlaybackDriver {
                override fun play() { asked += "play" }
                override fun pause() { asked += "pause" }
                override fun seekTo(positionMs: Long) {}
            })
            publish(1_000, 60_000, isPlaying = true, isBuffering = false)
        }
        setContent {
            HomebaseTheme(darkTheme = false) {
                VideoViewerLayout(
                    caption = "", style = VideoControlsStyle.Android, playback = playback, showUI = showUI, onToggleUI = { showUI = !showUI },
                    downloadProgress = null, onShare = null, onForward = null, topBar = {}, video = { Box(it.testTag("video")) },
                )
            }
        }
        onNodeWithTag("video").performTouchInput { swipeLeft() }
        waitForIdle()
        assertEquals(false, showUI, "after a swipe")

        onNodeWithTag("video").performTouchInput { click() }
        waitForIdle()
        assertEquals(true, showUI, "after a tap")
        onNodeWithTag("videoPlayPause").performClick()
        assertEquals(listOf("pause"), asked)
        assertEquals(true, showUI)

        onNodeWithTag("video").performTouchInput { swipeUp() }
        waitForIdle()
        assertEquals(true, showUI, "a swipe with the controls shown")
    }

    // Its bars sit around the video, where the still lands between them.
    @Test
    fun theBrowsersBarsDoNotWait() = runDesktopComposeUiTest(390, 844) {
        showLayout(VideoPlayback(), showUI = true, style = null, barsWait = { true }) { null }
        mainClock.advanceTimeBy(1_000)
        onAllNodesWithTag("topBar").assertCountEquals(1)
    }

    @Test
    fun aHiddenChromeShowsALongDownloadAsTheRingAlone() = runDesktopComposeUiTest(390, 844) {
        showLayout(VideoPlayback().apply { publish(0, 60_000, isPlaying = false, isBuffering = false) }) { 0.4f }
        mainClock.advanceTimeBy(400)
        onAllNodesWithTag("videoDownloading").assertCountEquals(0)
        mainClock.advanceTimeBy(200)
        onAllNodesWithTag("videoDownloading").assertCountEquals(1)
        onAllNodesWithTag("videoPlayPause").assertCountEquals(0)
    }

    @Test
    fun aVideoThatStartsWithinHalfASecondShowsNoRing() = runDesktopComposeUiTest(390, 844) {
        val playback = VideoPlayback().apply { publish(0, 60_000, isPlaying = true, isBuffering = true) }
        var progress by mutableStateOf<Float?>(1f)
        showLayout(playback) { progress }
        repeat(25) {
            mainClock.advanceTimeBy(16)
            onAllNodesWithTag("videoDownloading").assertCountEquals(0)
        }
        // Its first frame: the download is done with, and the player reports buffering for a few frames more.
        progress = null
        repeat(6) {
            mainClock.advanceTimeBy(16)
            onAllNodesWithTag("videoBuffering").assertCountEquals(0)
        }
        playback.publish(0, 60_000, isPlaying = true, isBuffering = false)
        mainClock.advanceTimeBy(1_000)
        onAllNodesWithTag("videoDownloading").assertCountEquals(0)
        onAllNodesWithTag("videoBuffering").assertCountEquals(0)
    }

    @Test
    fun withTheChromeShownTheTransportWaitsTheSameHalfSecond() = runDesktopComposeUiTest(390, 844) {
        val playback = VideoPlayback().apply { publish(0, 60_000, isPlaying = true, isBuffering = false) }
        var progress by mutableStateOf<Float?>(0.4f)
        showLayout(playback, showUI = true) { progress }
        mainClock.advanceTimeBy(400)
        onAllNodesWithTag("videoDownloading").assertCountEquals(0)
        mainClock.advanceTimeBy(200)
        onAllNodesWithTag("videoDownloading").assertCountEquals(1)

        // Playing, then a stall: the spinner after half a second of it, not before.
        progress = null
        mainClock.advanceTimeBy(100)
        playback.publish(5_000, 60_000, isPlaying = true, isBuffering = true)
        mainClock.advanceTimeBy(400)
        onAllNodesWithTag("videoBuffering").assertCountEquals(0)
        mainClock.advanceTimeBy(200)
        onAllNodesWithTag("videoBuffering").assertCountEquals(1)
    }

    @Test
    fun webWaitsTheSameHalfSecondForItsDownloadIndicator() = runDesktopComposeUiTest(390, 844) {
        showLayout(VideoPlayback(), style = null) { 0.4f }
        mainClock.advanceTimeBy(400)
        onAllNodesWithText("40%").assertCountEquals(0)
        mainClock.advanceTimeBy(200)
        onAllNodesWithText("40%").assertCountEquals(1)
    }

    @Test
    fun aVideoReplacingAnotherWaitsItsOwnHalfSecond() = runDesktopComposeUiTest(390, 844) {
        var playback by mutableStateOf(VideoPlayback())
        mainClock.autoAdvance = false
        setContent {
            HomebaseTheme(darkTheme = false) {
                VideoViewerLayout(
                    caption = "", style = VideoControlsStyle.Android, playback = playback, showUI = false, onToggleUI = {},
                    downloadProgress = 0.4f, onShare = null, onForward = null, topBar = {}, video = { Box(it) },
                )
            }
        }
        mainClock.advanceTimeBy(600)
        onAllNodesWithTag("videoDownloading").assertCountEquals(1)
        playback = VideoPlayback()
        // The first video's ring leaves as the ring it was.
        mainClock.advanceTimeBy(32)
        onAllNodesWithTag("videoBuffering").assertCountEquals(0)
        mainClock.advanceTimeBy(368)
        onAllNodesWithTag("videoDownloading").assertCountEquals(0)
        mainClock.advanceTimeBy(200)
        onAllNodesWithTag("videoDownloading").assertCountEquals(1)
    }

    @Test
    fun aRingFadesOutAsTheRingItWas() = runDesktopComposeUiTest(390, 844) {
        val playback = VideoPlayback().apply { publish(0, 60_000, isPlaying = true, isBuffering = true) }
        var progress by mutableStateOf<Float?>(null)
        showLayout(playback) { progress }
        mainClock.advanceTimeBy(1_000)
        onAllNodesWithTag("videoBuffering").assertCountEquals(1)

        // A stall ends: the spinner must not turn into a full download ring on its way out.
        playback.publish(0, 60_000, isPlaying = true, isBuffering = false)
        mainClock.advanceTimeBy(32)
        onAllNodesWithTag("videoDownloading").assertCountEquals(0)
        onAllNodesWithTag("videoBuffering").assertCountEquals(1)
        mainClock.advanceTimeBy(2_000)
        onAllNodesWithTag("videoBuffering").assertCountEquals(0)

        // A long download ends while the player still reports buffering: the ring must not turn into the spinner.
        progress = 0.6f
        mainClock.advanceTimeBy(1_000)
        onAllNodesWithTag("videoDownloading").assertCountEquals(1)
        playback.publish(0, 60_000, isPlaying = true, isBuffering = true)
        progress = null
        mainClock.advanceTimeBy(32)
        onAllNodesWithTag("videoBuffering").assertCountEquals(0)
        onAllNodesWithTag("videoDownloading").assertCountEquals(1)
        playback.publish(0, 60_000, isPlaying = true, isBuffering = false)
        mainClock.advanceTimeBy(2_000)
        onAllNodesWithTag("videoDownloading").assertCountEquals(0)
    }

    @Test
    fun anUploadOrSaveInProgressShowsTheChrome() = runDesktopComposeUiTest(390, 844) {
        var showUI by mutableStateOf(false)
        mainClock.autoAdvance = false
        setContent { ChromeWhenStopped(playing = true, failed = false, busy = true) { showUI = true } }
        mainClock.advanceTimeBy(32)
        assertEquals(true, showUI)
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
        setContent { HomebaseTheme(darkTheme = false) { VideoCenterTransport(playback, VideoControlsStyle.Android, downloadProgress = null) } }
        onAllNodesWithTag("videoSkipForward").assertCountEquals(0)

        playback.publish(5_000, 120_000, isPlaying = true, isBuffering = false)
        waitForIdle()
        onNodeWithTag("videoSkipForward").performClick()
        onNodeWithTag("videoSkipBack").performClick()
        assertEquals(listOf(20_000L, 5_000L), seeks)
    }

    @Test
    fun aFailedVideoShowsNoPlayButtonOverItsError() = runDesktopComposeUiTest(390, 844) {
        val playback = VideoPlayback().apply { publish(0, 60_000, isPlaying = false, isBuffering = false) }
        setContent {
            HomebaseTheme(darkTheme = false) {
                VideoViewerLayout(
                    caption = "", style = VideoControlsStyle.Android, playback = playback, showUI = true, onToggleUI = {},
                    downloadProgress = null, onShare = null, onForward = null, topBar = {},
                    video = { Box(it) { VideoErrorMessage(VideoFailure("This video can't be played.")) } }, failed = true,
                )
            }
        }
        onAllNodesWithTag("videoPlayPause").assertCountEquals(0)
    }

    @Test
    fun aMenuWithOnlyGoToMessageStillOpensAndClosesBeforeItRuns() = runDesktopComposeUiTest(390, 844) {
        var went = 0
        setContent {
            HomebaseTheme(darkTheme = false) {
                FullScreenVideoTopBar(
                    "", null, false, onDismiss = {}, onSave = null, isDownloading = false, uploadStatus = null,
                    extraActions = {}, menuItems = emptyList(), onNavigateToMessage = { went++ },
                )
            }
        }
        onNodeWithContentDescription("Conversation options").performClick()
        onNodeWithText("Go to message").performClick()
        waitForIdle()
        assertEquals(1, went)
        onAllNodesWithText("Go to message").assertCountEquals(0)
    }

    @Test
    fun theCentredTransportKeepsTheMiddleUnlessTheBarsReachIt() {
        assertEquals(0, clearOfBars(height = 2000, topBar = 200, bottomBar = 400, transport = 200))
        // A short screen whose bottom bar reaches past the middle: it moves up into the space left.
        assertEquals(-100, clearOfBars(height = 800, topBar = 100, bottomBar = 430, transport = 140))
        // No room at all: midway between the bars.
        assertEquals(-100, clearOfBars(height = 400, topBar = 100, bottomBar = 300, transport = 100))
    }

    @Test
    fun photosTitleADayOverItsTimeAndOthersKeepTheirRecencyLine() = runDesktopComposeUiTest(390, 844) {
        val now = kotlin.time.Clock.System.now()
        var titledByDay by mutableStateOf(true)
        var name by mutableStateOf("")
        setContent { HomebaseTheme(darkTheme = false) { id.homebase.chat.widget.ViewerTitle(name, now, "Original", titledByDay) } }
        onNodeWithText("Today").assertExists()
        onNodeWithText("Original", substring = true).assertExists()
        titledByDay = false
        waitForIdle()
        onAllNodesWithText("Today").assertCountEquals(0)
        onNodeWithText("Just now").assertExists()
        name = "Samwise Gamgee"
        waitForIdle()
        onNodeWithText("Samwise Gamgee").assertExists()
    }

    private enum class Size(val width: Int, val height: Int) { Phone(390, 844), Wide(1280, 800) }

    private class Shot(
        val name: String,
        val durationMs: Long = 95_000,
        val positionMs: Long = 31_000,
        val showUI: Boolean = true,
        val buffering: Boolean = false,
        val error: Boolean = false,
        val downloadProgress: Float? = null,
    )

    private val shots = listOf(
        Shot("shown"),
        Shot("hidden", showUI = false),
        Shot("buffering", buffering = true),
        Shot("downloading", downloadProgress = 0.4f),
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
                            downloadProgress = shot.downloadProgress,
                            failed = shot.error,
                            onShare = {},
                            onForward = {},
                            topBar = { FullScreenVideoTopBar(data.title, data.userDate, false, {}, {}, false, null, {}, emptyList(), modifier = it) },
                            video = { modifier ->
                                Box(modifier, contentAlignment = Alignment.Center) {
                                    if (shot.error) {
                                        VideoErrorMessage(VideoFailure("This video can't be played."))
                                    } else {
                                        Box(Modifier.matchParentSize().background(Color(0xFF3B5B4A)))
                                    }
                                }
                            },
                        )
                    }
                }
                // Past the half second a ring waits before it shows.
                mainClock.advanceTimeBy(600)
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
