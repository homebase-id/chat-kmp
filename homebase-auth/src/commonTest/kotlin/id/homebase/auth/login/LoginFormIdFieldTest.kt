package id.homebase.auth.login

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class LoginFormIdFieldTest {

    private val inputs = mutableListOf<String>()
    private val signIns = mutableListOf<String>()

    private fun ComposeUiTest.showForm(homebaseId: () -> String) {
        setContent {
            MaterialTheme {
                LoginForm(
                    homebaseId = homebaseId(),
                    onIdentityInput = { inputs += it },
                    onLoginClick = { signIns += it },
                    onCreateAccountClick = {},
                )
            }
        }
    }

    @Test
    fun typing_reportsTheDottedId_andTheButtonSignsInWithIt() = runComposeUiTest {
        showForm { "" }
        onNode(hasSetTextAction()).performTextInput("Frodo DotYou.Cloud")
        waitForIdle()
        assertEquals("frodo.dotyou.cloud", inputs.last())
        onNodeWithTag("login_button").performClick()
        assertEquals(listOf("frodo.dotyou.cloud"), signIns)
    }

    @Test
    fun imeDone_signsInWithTheTypedId() = runComposeUiTest {
        showForm { "" }
        val field = onNode(hasSetTextAction())
        field.performTextInput("frodo dotyou")
        field.performImeAction()
        assertEquals(listOf("frodo.dotyou"), signIns)
    }

    @Test
    fun aNewHomebaseId_reseedsTheField_withoutReportingInput() = runComposeUiTest {
        var homebaseId by mutableStateOf("")
        showForm { homebaseId }
        onNode(hasSetTextAction()).performTextInput("fro")
        waitForIdle()
        inputs.clear()
        // Sign-up hands back the domain it created while the form is on screen.
        homebaseId = "sam.dotyou.cloud"
        waitForIdle()
        onNodeWithTag("login_button").performClick()
        assertEquals(listOf("sam.dotyou.cloud"), signIns)
        assertEquals(emptyList(), inputs)
    }

    @Test
    fun theTypedIdEchoedBack_keepsTheFieldAndItsFocus() = runComposeUiTest {
        var homebaseId by mutableStateOf("")
        showForm { homebaseId }
        val field = onNode(hasSetTextAction())
        field.performTextInput("frodo dotyou")
        field.assertIsFocused()
        // Signing in writes the id it signs in with back into homebaseId.
        homebaseId = "frodo.dotyou"
        waitForIdle()
        onNode(hasSetTextAction()).assertIsFocused()
    }

    @Test
    fun aSeedHandedBackAgain_replacesWhatWasTyped_andTheButtonSendsWhatIsShown() = runComposeUiTest {
        var homebaseId by mutableStateOf("")
        showForm { homebaseId }
        homebaseId = "sam.dotyou.cloud"
        waitForIdle()
        val field = onNode(hasSetTextAction())
        field.performTextReplacement("samx.dotyou.cloud")
        homebaseId = "samx.dotyou.cloud"
        waitForIdle()
        field.performTextReplacement("sam2")
        homebaseId = "sam.dotyou.cloud"
        waitForIdle()
        onNodeWithTag("login_button").performClick()
        assertEquals(listOf("sam.dotyou.cloud"), signIns)
        field.assert(hasText("sam.dotyou.cloud"))
    }

    @Test
    fun aTrailingPeriodOrSpace_isDroppedFromTheIdSignedInWith() = runComposeUiTest {
        showForm { "" }
        val field = onNode(hasSetTextAction())
        field.performTextInput("frodo.dotyou.")
        waitForIdle()
        assertEquals("frodo.dotyou", inputs.last())
        onNodeWithTag("login_button").performClick()
        field.performTextReplacement("frodo dotyou ")
        field.performImeAction()
        assertEquals(listOf("frodo.dotyou", "frodo.dotyou"), signIns)
    }
}
