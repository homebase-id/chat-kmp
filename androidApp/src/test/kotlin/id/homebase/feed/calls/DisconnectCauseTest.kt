package id.homebase.feed.calls

import android.telecom.DisconnectCause
import id.homebase.chat.services.calling.CallEndReason
import id.homebase.chat.services.calling.FailReason
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DisconnectCauseTest {
    @Test
    fun `every end reason maps to a cause Android 14's CallControl disconnect accepts`() {
        val accepted = setOf(DisconnectCause.LOCAL, DisconnectCause.REMOTE, DisconnectCause.MISSED, DisconnectCause.REJECTED)
        val reasons = listOf(
            CallEndReason.Hangup(remote = true), CallEndReason.Hangup(remote = false), CallEndReason.Declined,
            CallEndReason.Missed, CallEndReason.Busy, CallEndReason.Cancelled, CallEndReason.AnsweredElsewhere,
            CallEndReason.DeclinedElsewhere,
        ) + FailReason.entries.map { CallEndReason.Failed(it) }

        reasons.forEach { assertTrue(it.disconnectCause() in accepted, "$it") }
    }

    @Test
    fun `who ended the call survives the mapping`() {
        assertEquals(DisconnectCause.REMOTE, CallEndReason.Hangup(remote = true).disconnectCause())
        assertEquals(DisconnectCause.LOCAL, CallEndReason.Hangup(remote = false).disconnectCause())
        assertEquals(DisconnectCause.REJECTED, CallEndReason.Declined.disconnectCause())
        assertEquals(DisconnectCause.MISSED, CallEndReason.Missed.disconnectCause())
    }
}
