package id.homebase.chat.widget.video

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.NetworkException
import id.homebase.core.ui.theme.HomebaseTheme
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class VideoFailureTest {
    private val failures = VideoFailures(unreachable = "Couldn't reach your Homebase.", unplayable = "Unable to play this video.")

    @Test
    fun aLostConnectionAnywhereInTheCauseChainCanBeRetried() {
        val unreachable = VideoFailure("Couldn't reach your Homebase.", retryable = true)
        assertEquals(unreachable, failures.of(NetworkException(IOException("timeout"))))
        assertEquals(unreachable, failures.of(IllegalStateException("player", RuntimeException(IOException("reset")))))
    }

    @Test
    fun anythingElseCannot() {
        val unplayable = VideoFailure("Unable to play this video.", retryable = false)
        assertEquals(unplayable, failures.of(IllegalStateException("Failed to download video")))
        assertEquals(unplayable, failures.of(null))
    }

    @Test
    fun tryAgainIsOfferedForAFailureThatCanBeRetried() = runDesktopComposeUiTest(390, 844) {
        var retries = 0
        setContent { HomebaseTheme(darkTheme = false) { VideoErrorMessage(VideoFailure("Couldn't reach your Homebase.", retryable = true), onRetry = { retries++ }) } }
        onNodeWithText("Couldn't reach your Homebase.").assertExists()
        onNodeWithTag("videoRetry").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun noTryAgainUnderAFailureThatWouldRepeat() = runDesktopComposeUiTest(390, 844) {
        setContent { HomebaseTheme(darkTheme = false) { VideoErrorMessage(VideoFailure("Unable to play this video."), onRetry = {}) } }
        onAllNodesWithTag("videoRetry").assertCountEquals(0)
    }

    @Test
    fun noTryAgainWhereTheCallerCannotRetry() = runDesktopComposeUiTest(390, 844) {
        setContent { HomebaseTheme(darkTheme = false) { VideoErrorMessage(VideoFailure("Couldn't reach your Homebase.", retryable = true)) } }
        onAllNodesWithTag("videoRetry").assertCountEquals(0)
    }
}
