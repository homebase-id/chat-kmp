package id.homebase.core.ui.screens.email

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.client.FailureKind
import id.homebase.api.sync.FirstSync
import id.homebase.core.ui.screens.email.setup.EmailSetupStep
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class EmailFirstSyncTest {
    private var state by mutableStateOf(EmailBody.Setup to EmailSetup(EmailSetupStep.NeedsAppPassword, FirstSync.Running))
    private val drawn = mutableListOf<EmailBody>()
    private var retries = 0

    private fun shows(test: androidx.compose.ui.test.ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            MaterialTheme {
                EmailBodies(state.first, state.second, onSyncAgain = { retries++ }) {
                    drawn += it
                    Text("$it")
                }
            }
        }
        waitForIdle()
        test()
    }

    @Test
    fun theSetUpNeverShowsWhenTheFirstSyncBringsACredential() = shows {
        assertEquals(emptyList(), drawn)

        state = EmailBody.Home to EmailSetup(EmailSetupStep.Complete, FirstSync.Ended)
        waitForIdle()

        assertEquals(setOf(EmailBody.Home), drawn.toSet())
    }

    @Test
    fun theSetUpShowsOnceTheFirstSyncBroughtNoneAndAFailureIsTriedAgain() = shows {
        state = state.first to state.second.copy(firstSync = FirstSync.Failed(FailureKind.Other))
        onNodeWithText("Couldn't load Email.").assertExists()
        onNodeWithText("Try again").performClick()
        runOnIdle { assertEquals(1, retries) }
        assertEquals(emptyList(), drawn)

        state = state.first to state.second.copy(firstSync = FirstSync.Ended)
        waitForIdle()
        assertEquals(setOf(EmailBody.Setup), drawn.toSet())
    }

    @Test
    fun onlyWhatTheDriveHoldsIsWaitedFor() = shows {
        for ((body, step) in listOf(EmailBody.Home to EmailSetupStep.Complete, EmailBody.Setup to EmailSetupStep.NeedsDrive, EmailBody.Onboarding to EmailSetupStep.NeedsAppPassword)) {
            drawn.clear()
            state = body to EmailSetup(step, FirstSync.Running)
            waitForIdle()
            assertEquals(true, body in drawn, "$body at $step")
        }
    }

    @Test
    fun theHomeOfSomeoneWhoLostEmailWaitsForItsKeysToo() = shows {
        state = EmailBody.Home to EmailSetup(EmailSetupStep.NeedsAppPassword, FirstSync.Failed(FailureKind.Other))
        waitForIdle()

        onNodeWithText("Try again").assertExists()
        assertEquals(emptyList(), drawn)
    }
}
