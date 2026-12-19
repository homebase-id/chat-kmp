package id.homebase.core.ui

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalSharedTransitionApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ViewerHostAndroidTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun theScreenComesBackWithWhatItSaved() {
        var open by mutableStateOf<String?>(null)
        rule.setContent {
            ViewerHost(
                open = open,
                onClose = { open = null },
                viewer = { item, _, _ -> BasicText("viewer $item") },
            ) { _, _ ->
                var taps by rememberSaveable { mutableStateOf(0) }
                BasicText("screen $taps", Modifier.clickable { taps++ })
            }
        }
        rule.onNodeWithText("screen 0").performClick()
        open = "photo"
        rule.onNodeWithText("viewer photo").assertExists()
        rule.onNodeWithText("screen 1").assertDoesNotExist()
        open = null
        rule.onNodeWithText("screen 1").assertExists()
    }
}
