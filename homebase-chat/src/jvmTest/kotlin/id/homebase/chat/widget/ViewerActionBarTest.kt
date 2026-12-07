package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Share
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import com.russhwolf.settings.PreferencesSettings
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.widget.video.VideoControlsStyle
import id.homebase.chat.widget.video.VideoPlayback
import id.homebase.core.media.subsample.landed
import id.homebase.core.settings.UserPreferences
import id.homebase.core.ui.theme.HomebaseTheme
import java.util.prefs.Preferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module

// Google Photos on a Pixel 5: actions 52 dp tall, ending 6.5 dp above the navigation inset.
@OptIn(ExperimentalTestApi::class, ExperimentalSharedTransitionApi::class)
class ViewerActionBarTest {

    private val actions = listOf("Share", "Add to", "Bin").map { ViewerAction(it, Icons.Outlined.Share) {} }

    @Test
    fun `the bar is no taller than Google Photos' bar`() = runComposeUiTest {
        setContent { HomebaseTheme(darkTheme = true) { Box(Modifier.width(393.dp).testTag("bar")) { ViewerActionBar(actions) } } }
        onNodeWithText("Add to").assertHeightIsEqualTo(52.dp)
        onNodeWithTag("bar").assertHeightIsEqualTo(58.dp)
    }

    private fun ComposeUiTest.showViewer(visible: () -> Boolean = { true }, onFlight: (landed: Boolean) -> Unit = {}) {
        val koin = koinApplication {
            modules(module {
                single { AvatarResolver(MutableStateFlow(emptyList())) }
                single { UserPreferences(PreferencesSettings(Preferences.userRoot().node("/id/homebase/test"))) }
                single { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
                single { LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob())) }
            })
        }
        setContent {
            KoinIsolatedContext(koin) {
                HomebaseTheme(darkTheme = true) {
                    SharedTransitionLayout {
                        AnimatedVisibility(visible = visible()) {
                            val landed = transition.landed
                            SideEffect { onFlight(landed) }
                            FullScreenMediaViewer(
                                data = FullScreenOverlay.ViewMessageData(
                                    messageId = Uuid.random(), title = "Nov 23", userDate = Instant.fromEpochMilliseconds(0), content = "",
                                    fileId = Uuid.random(), driveId = Uuid.random(),
                                    payloads = listOf(PayloadDescriptor(key = "photo_main", contentType = "image/jpeg")),
                                    keyHeader = KeyHeader.empty(), selectedPayloadKey = "photo_main",
                                ),
                                actions = actions,
                                onDismiss = {},
                                sharedTransitionScope = this@SharedTransitionLayout,
                                animatedVisibilityScope = this,
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `the photo viewer adds nothing around the bar`() = runDesktopComposeUiTest(390, 844) {
        showViewer()
        assertActionsEndSixAboveTheBottom()
    }

    @Test
    fun `the bars come in once the open has landed and go as a close starts`() = runDesktopComposeUiTest(390, 844) {
        var open by mutableStateOf(false)
        var landed: Boolean? = null
        mainClock.autoAdvance = false
        showViewer({ open }) { landed = it }
        fun bars() = onAllNodesWithText("Add to").fetchSemanticsNodes().size
        // Every frame of a flight, with the viewer on screen, has no bars.
        fun flightFrames(): Int {
            var frames = 0
            repeat(200) {
                mainClock.advanceTimeByFrame()
                if (landed == false) {
                    assertEquals(0, bars(), "frame $frames of the flight")
                    frames++
                }
            }
            return frames
        }

        open = true
        assertTrue(flightFrames() > 3, "the open ran over several frames")
        assertEquals(true, landed)
        assertEquals(1, bars(), "landed")

        open = false
        assertTrue(flightFrames() > 3, "the close ran over several frames")
    }

    @Test
    fun `a tap during the open does not hide bars that have not come in`() = runDesktopComposeUiTest(390, 844) {
        var open by mutableStateOf(false)
        var landed: Boolean? = null
        mainClock.autoAdvance = false
        showViewer({ open }) { landed = it }

        open = true
        repeat(3) { mainClock.advanceTimeByFrame() }
        assertEquals(false, landed)
        onRoot().performTouchInput { click(center) }
        mainClock.advanceTimeBy(3_000)
        assertEquals(1, onAllNodesWithText("Add to").fetchSemanticsNodes().size)
    }

    @Test
    fun `the video viewer adds nothing under the bar`() = runDesktopComposeUiTest(390, 844) {
        val playback = VideoPlayback().apply { publish(0, 60_000, isPlaying = false, isBuffering = false) }
        setContent {
            HomebaseTheme(darkTheme = true) {
                VideoViewerLayout(
                    caption = "", style = VideoControlsStyle.Android, playback = playback, showUI = true, onToggleUI = {},
                    downloadProgress = null, onShare = null, onForward = null, actions = actions, topBar = {}, video = { Box(it) },
                )
            }
        }
        assertActionsEndSixAboveTheBottom()
    }

    private fun ComposeUiTest.assertActionsEndSixAboveTheBottom() {
        waitForIdle()
        val action = onNodeWithText("Add to").getBoundsInRoot()
        assertEquals(52.dp, action.bottom - action.top)
        assertEquals(onRoot().getBoundsInRoot().bottom - 6.dp, action.bottom)
    }
}
