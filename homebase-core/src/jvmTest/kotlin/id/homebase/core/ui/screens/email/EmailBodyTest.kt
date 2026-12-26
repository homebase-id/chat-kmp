package id.homebase.core.ui.screens.email

import id.homebase.api.client.FailureKind
import id.homebase.api.sync.FirstSync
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

    private fun installed(step: EmailSetupStep, firstSync: FirstSync) = emailBody(
        resolving = false, statusUnavailable = false, noServer = false, installed = true, step = step, missing = false, hookRan = true, firstSync = firstSync,
    )

    @Test
    fun noSetUpStepShowsBeforeTheDrivesFirstSyncHasEnded() {
        for (step in listOf(EmailSetupStep.NeedsMailbox, EmailSetupStep.NeedsKey, EmailSetupStep.NeedsAppPassword)) {
            assertEquals(EmailBody.Busy, installed(step, FirstSync.Running), "$step")
            assertEquals(EmailBody.LoadFailed, installed(step, FirstSync.Failed(FailureKind.Network)), "$step")
            assertEquals(EmailBody.Setup, installed(step, FirstSync.Ended), "$step")
        }
        assertEquals(EmailBody.Home, installed(EmailSetupStep.Complete, FirstSync.Running), "what's here already shows")
    }

    @Test
    fun theServersStepsShowTheChecklistWhateverTheGate() {
        assertEquals(EmailBody.Setup, body(EmailSetupStep.NeedsMailbox, missing = false))
        assertEquals(EmailBody.Home, body(EmailSetupStep.Complete, missing = true))
    }
}
