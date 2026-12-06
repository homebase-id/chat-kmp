package id.homebase.chat.widget.video

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.NetworkException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.ServerException
import id.homebase.core.ui.theme.HomebaseTheme
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class VideoFailureTest {
    private val unreachable = VideoFailure("Couldn't reach your Homebase.", retryable = true)
    private val busy = VideoFailure("Your Homebase is busy.", retryable = true)
    private val unplayable = VideoFailure("Unable to play this video.")
    private val failures = VideoFailures(unreachable.message, busy.message, unplayable.message)

    @Test
    fun aLostConnectionAnywhereInTheCauseChainCanBeRetried() {
        assertEquals(unreachable, failures.of(NetworkException(IOException("timeout"))))
        // As Android's player reports a segment it couldn't fetch.
        assertEquals(unreachable, failures.of(IllegalStateException("player", IOException("chunk", NetworkException(IOException("reset"))))))
    }

    @Test
    fun aBusyServerCanBeRetriedAndIsNotCalledALostConnection() {
        assertEquals(busy, failures.of(ServerException(503, null, null)))
        assertEquals(busy, failures.of(IllegalStateException("player", ServerException(429, null, null))))
    }

    @Test
    fun aFileThatIsNotThereCannotBeRetried() = assertEquals(unplayable, failures.of(NotFoundException()))

    @Test
    fun aFailureOnTheDeviceNeverBlamesTheConnection() {
        assertEquals(unplayable, failures.of(IOException("No space left on device")))
        assertEquals(unplayable, failures.of(IllegalStateException("player", IOException("not an MP4"))))
    }

    @Test
    fun anythingElseCannotBeRetried() {
        assertEquals(unplayable, failures.of(IllegalStateException("Failed to download video")))
        assertEquals(unplayable, failures.of(null))
    }

    @Test
    fun tryAgainIsOfferedForAFailureThatCanBeRetried() = runDesktopComposeUiTest(390, 844) {
        var retries = 0
        setContent { HomebaseTheme(darkTheme = false) { VideoErrorMessage(unreachable, onRetry = { retries++ }) } }
        onNodeWithText(unreachable.message).assertExists()
        onNodeWithTag("videoRetry").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun noTryAgainUnderAFailureThatWouldRepeat() = runDesktopComposeUiTest(390, 844) {
        setContent { HomebaseTheme(darkTheme = false) { VideoErrorMessage(unplayable, onRetry = {}) } }
        onAllNodesWithTag("videoRetry").assertCountEquals(0)
    }

    @Test
    fun noTryAgainWhereTheCallerCannotRetry() = runDesktopComposeUiTest(390, 844) {
        setContent { HomebaseTheme(darkTheme = false) { VideoErrorMessage(unreachable) } }
        onAllNodesWithTag("videoRetry").assertCountEquals(0)
    }
}
