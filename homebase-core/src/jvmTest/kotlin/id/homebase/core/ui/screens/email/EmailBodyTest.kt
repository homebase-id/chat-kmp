package id.homebase.core.ui.screens.email

import id.homebase.core.ui.screens.email.setup.EmailSetupStep
import kotlin.test.Test
import kotlin.test.assertEquals

class EmailBodyTest {
    private fun body(step: EmailSetupStep, missing: Boolean, hookRan: Boolean = false) =
        emailBody(resolving = false, statusUnavailable = false, noServer = false, installed = true, step = step, missing = missing, hookRan = hookRan)

    @Test
    fun whileTheCheckOrTheHookRunsTheChecklistWaits() {
        assertEquals(EmailBody.Busy, body(EmailSetupStep.NeedsPermissions, missing = false))
        assertEquals(EmailBody.Busy, body(EmailSetupStep.NeedsDrive, missing = false))
    }

    @Test
    fun aDriveStillMissingOnceTheHookRanShowsTheChecklistToTryAgain() {
        assertEquals(EmailBody.Setup, body(EmailSetupStep.NeedsDrive, missing = false, hookRan = true))
        assertEquals(EmailBody.Busy, body(EmailSetupStep.NeedsPermissions, missing = false, hookRan = true))
    }

    @Test
    fun aGrantMissingEmailsDriveShowsTheChecklistToAskAgain() {
        assertEquals(EmailBody.Setup, body(EmailSetupStep.NeedsPermissions, missing = true))
        assertEquals(EmailBody.Setup, body(EmailSetupStep.NeedsDrive, missing = true))
    }

    @Test
    fun runAsksForPermissionsAndMountsTheDriveAgainBeforeTheServersSteps() {
        assertEquals(EmailRun.AskAgain, emailRun(EmailSetupStep.NeedsPermissions, missing = false))
        assertEquals(EmailRun.AskAgain, emailRun(EmailSetupStep.NeedsDrive, missing = true))
        assertEquals(EmailRun.Reinstall, emailRun(EmailSetupStep.NeedsDrive, missing = false))
    }

    @Test
    fun runOnTheServersStepsRunsTheSetupWhateverIsMissing() {
        for (step in listOf(EmailSetupStep.NeedsMailbox, EmailSetupStep.NeedsKey, EmailSetupStep.NeedsAppPassword)) {
            assertEquals(EmailRun.RunSetup, emailRun(step, missing = true), "$step")
        }
    }

    @Test
    fun theServersStepsShowTheChecklistWhateverTheGate() {
        assertEquals(EmailBody.Setup, body(EmailSetupStep.NeedsMailbox, missing = false))
        assertEquals(EmailBody.Home, body(EmailSetupStep.Complete, missing = true))
    }
}
