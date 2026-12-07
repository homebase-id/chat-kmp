package id.homebase.chat.calling

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class PeerNameTest {

    @Test
    fun aMalformedPeerShowsAsItCame() = runDesktopComposeUiTest {
        setContent { Text(rememberPeerName("not a homebase id")) }

        onNodeWithText("not a homebase id").assertExists()
    }
}
