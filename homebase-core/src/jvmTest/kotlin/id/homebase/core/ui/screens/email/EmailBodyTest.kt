package id.homebase.core.ui.screens.email

import id.homebase.core.ui.screens.email.setup.EmailSetupStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class EmailBodyTest {
    private val steps = listOf(
        EmailSetupStep.NeedsPermissions, EmailSetupStep.NeedsDrive, EmailSetupStep.NeedsMailbox, EmailSetupStep.NeedsKey,
        EmailSetupStep.NeedsAppPassword, EmailSetupStep.Complete,
    )
    private val lost = EmailPlan.Lost(Instant.fromEpochMilliseconds(0))

    private fun body(
        step: EmailSetupStep, missing: Boolean, hookRan: Boolean = false, plan: EmailPlan = EmailPlan.Included, installed: Boolean = true,
        resolving: Boolean = false, statusUnavailable: Boolean = false, noServer: Boolean = false,
    ) = emailBody(resolving, statusUnavailable, noServer, plan, installed, step, missing, hookRan)

    @Test
    fun aPlanWithoutEmailTakesThePlaceOfOnboardingAndEverySetupStep() {
        for (step in steps) for (installed in listOf(true, false)) for (missing in listOf(true, false)) {
            assertEquals(EmailBody.NotInPlan, body(step, missing, plan = EmailPlan.NotIncluded, installed = installed), "$step $installed $missing")
        }
    }

    @Test
    fun anAnswerStillComingAFailedOneAndAServerWithoutEmailComeBeforeThePlan() {
        val step = EmailSetupStep.NeedsMailbox
        assertEquals(EmailBody.Busy, body(step, missing = false, plan = EmailPlan.NotIncluded, resolving = true))
        assertEquals(EmailBody.StatusUnavailable, body(step, missing = false, plan = EmailPlan.NotIncluded, statusUnavailable = true))
        assertEquals(EmailBody.NoServer, body(step, missing = false, plan = EmailPlan.NotIncluded, noServer = true))
    }

    @Test
    fun someoneWhoLostEmailKeepsTheHomeAndNeverGetsAStepTheServerRefuses() {
        for (step in listOf(EmailSetupStep.NeedsKey, EmailSetupStep.NeedsAppPassword, EmailSetupStep.Complete)) {
            assertEquals(EmailBody.Home, body(step, missing = false, plan = lost), "$step")
        }
    }

    @Test
    fun someoneWhoLostEmailStillTurnsItOnForANewDevice() {
        assertEquals(EmailBody.Onboarding, body(EmailSetupStep.NeedsPermissions, missing = false, plan = lost, installed = false))
        assertEquals(EmailBody.Setup, body(EmailSetupStep.NeedsDrive, missing = true, plan = lost))
    }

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
