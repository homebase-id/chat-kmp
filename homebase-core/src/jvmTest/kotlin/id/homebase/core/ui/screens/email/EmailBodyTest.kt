package id.homebase.core.ui.screens.email

import id.homebase.core.ui.screens.email.setup.EmailSetupStep
import kotlin.test.Test
import kotlin.test.assertEquals

class EmailBodyTest {
    private fun body(step: EmailSetupStep, missing: Boolean) =
        emailBody(resolving = false, statusUnavailable = false, noServer = false, installed = true, step = step, missing = missing)

    @Test
    fun whileTheCheckOrTheHookRunsTheChecklistWaits() {
        assertEquals(EmailBody.Busy, body(EmailSetupStep.NeedsPermissions, missing = false))
        assertEquals(EmailBody.Busy, body(EmailSetupStep.NeedsDrive, missing = false))
    }

    @Test
    fun aGrantMissingEmailsDriveShowsTheChecklistToAskAgain() {
        assertEquals(EmailBody.Setup, body(EmailSetupStep.NeedsPermissions, missing = true))
        assertEquals(EmailBody.Setup, body(EmailSetupStep.NeedsDrive, missing = true))
    }

    @Test
    fun theServersStepsShowTheChecklistWhateverTheGate() {
        assertEquals(EmailBody.Setup, body(EmailSetupStep.NeedsMailbox, missing = false))
        assertEquals(EmailBody.Home, body(EmailSetupStep.Complete, missing = true))
    }
}
