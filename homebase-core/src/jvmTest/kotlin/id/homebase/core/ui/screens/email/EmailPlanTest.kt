package id.homebase.core.ui.screens.email

import id.homebase.api.client.mail.MailAppStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

class EmailPlanTest {
    private val endsAt = Instant.fromEpochMilliseconds(1_801_094_400_000)

    private fun plan(allowed: Boolean?, mailbox: Boolean, ends: Instant? = null) =
        MailAppStatus(tenantMailEnabled = true, emailAllowed = allowed, mailboxProvisioned = mailbox, emailEndsAt = ends?.toEpochMilliseconds()).emailPlan()

    @Test
    fun allowedOrAServerThatDoesntSayIsAsBefore() {
        assertEquals(EmailPlan.Included, (null as MailAppStatus?).emailPlan())
        for (allowed in listOf(true, null)) for (mailbox in listOf(true, false)) for (ends in listOf(endsAt, null)) {
            assertEquals(EmailPlan.Included, plan(allowed, mailbox, ends), "$allowed $mailbox $ends")
        }
    }

    @Test
    fun aNoIsThePlanScreenWithoutAMailboxAndTheNoticeWithOne() {
        assertEquals(EmailPlan.NotIncluded, plan(allowed = false, mailbox = false))
        assertEquals(EmailPlan.NotIncluded, plan(allowed = false, mailbox = false, ends = endsAt))
        assertEquals(EmailPlan.Lost(endsAt), plan(allowed = false, mailbox = true, ends = endsAt))
    }

    @Test
    fun aMailboxWithNoEndIsAsBeforeWhileNothingIsRefused() =
        assertEquals(EmailPlan.Included, plan(allowed = false, mailbox = true))

    @Test
    fun theNoticeChangesAtTheEnd() {
        val lost = EmailPlan.Lost(endsAt)
        assertEquals(EmailLostNotice.StillReceiving(endsAt), lost.notice(endsAt - 30.days))
        assertEquals(EmailLostNotice.StillReceiving(endsAt), lost.notice(endsAt - 1.milliseconds))
        assertEquals(EmailLostNotice.Off, lost.notice(endsAt))
        assertEquals(EmailLostNotice.Off, lost.notice(endsAt + 1.days))
        assertNull(EmailPlan.Included.notice(endsAt))
        assertNull(EmailPlan.NotIncluded.notice(endsAt))
    }
}
