package id.homebase.chat.viewonce

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class ViewOnceViewerFailedTest {
    @Test
    fun aPlayerThatSaysWhyIsHeardAndADownloadKeepsTheConnectionHint() = runSkikoComposeUiTest {
        var reason: String? by androidx.compose.runtime.mutableStateOf("VLC is required for video playback.")
        setContent { MaterialTheme { ViewOnceViewerFailed(onRetry = {}, reason = reason) } }
        onNodeWithText("VLC is required for video playback.").assertExists()
        onNodeWithText("Check your connection and try again.").assertDoesNotExist()
        reason = null
        waitForIdle()
        onNodeWithText("Check your connection and try again.").assertExists()
    }
}
