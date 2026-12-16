package id.homebase.core.ui.screens.email

import id.homebase.core.ui.screens.email.setup.EmailSetupStep
import kotlin.test.Test
import kotlin.test.assertEquals

class EmailBodyTest {
    private fun body(step: EmailSetupStep, hookRan: Boolean) =
        emailBody(resolving = false, statusUnavailable = false, noServer = false, installed = true, step = step, hookRan = hookRan)

    @Test
    fun beforeTheHookHasRunTheChecklistWaits() {
        assertEquals(EmailBody.Busy, body(EmailSetupStep.NeedsPermissions, hookRan = false))
        assertEquals(EmailBody.Busy, body(EmailSetupStep.NeedsDrive, hookRan = false))
    }

    @Test
    fun aDriveNotMountedYetWaitsForItsMount() {
        assertEquals(EmailBody.Busy, body(EmailSetupStep.NeedsDrive, hookRan = true))
    }

    @Test
    fun missingPermissionsAfterTheHookShowTheChecklist() {
        assertEquals(EmailBody.Setup, body(EmailSetupStep.NeedsPermissions, hookRan = true))
    }

    @Test
    fun theServersStepsShowTheChecklistWithoutTheHook() {
        assertEquals(EmailBody.Setup, body(EmailSetupStep.NeedsMailbox, hookRan = false))
        assertEquals(EmailBody.Home, body(EmailSetupStep.Complete, hookRan = false))
    }
}
