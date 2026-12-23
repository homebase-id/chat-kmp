package id.homebase.chat.calling

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.PlatformType
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class CallConfirmTest {

    private val peer = "not a homebase id"

    @Test
    fun eachPlatformAsksAsSignalDoes() {
        assertEquals(CallAsk.Confirm, callAsk(PlatformType.ANDROID, video = false))
        assertEquals(CallAsk.Nothing, callAsk(PlatformType.ANDROID, video = true))
        assertEquals(CallAsk.Nothing, callAsk(PlatformType.IOS, video = false))
        assertEquals(CallAsk.Nothing, callAsk(PlatformType.IOS, video = true))
        for (video in listOf(false, true)) {
            assertEquals(CallAsk.Lobby, callAsk(PlatformType.JVM, video))
            assertEquals(CallAsk.Lobby, callAsk(PlatformType.JS, video))
        }
    }

    private fun start(platform: PlatformType, video: Boolean, answer: String?): List<Pair<String, Boolean>> {
        val placed = mutableListOf<Pair<String, Boolean>>()
        runDesktopComposeUiTest {
            setContent {
                val start = rememberConfirmedCall(platform, avatar = { _, _, size -> testPeerAvatar(size) }) { p, v -> placed += p to v }
                LaunchedEffect(Unit) { start(peer, video) }
            }
            waitForIdle()
            if (answer != null) {
                assertEquals(emptyList(), placed)
                onNodeWithText(answer).performClick()
                waitForIdle()
            }
            onNodeWithText(peer).assertDoesNotExist()
        }
        return placed
    }

    @Test
    fun cancelPlacesNoCall() {
        assertEquals(emptyList(), start(PlatformType.ANDROID, video = false, answer = "Cancel"))
        assertEquals(emptyList(), start(PlatformType.JVM, video = true, answer = "Cancel"))
    }

    @Test
    fun confirmingPlacesTheCallAsked() {
        assertEquals(listOf(peer to false), start(PlatformType.ANDROID, video = false, answer = "Call"))
        assertEquals(listOf(peer to true), start(PlatformType.JVM, video = true, answer = "Start"))
    }

    @Test
    fun withNothingToAskTheCallStartsAtOnce() {
        assertEquals(listOf(peer to true), start(PlatformType.ANDROID, video = true, answer = null))
        assertEquals(listOf(peer to false), start(PlatformType.IOS, video = false, answer = null))
    }
}
