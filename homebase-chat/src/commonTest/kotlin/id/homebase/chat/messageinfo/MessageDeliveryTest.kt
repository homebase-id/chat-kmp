package id.homebase.chat.messageinfo

import id.homebase.api.client.drives.files.RecipientTransferHistoryEntry
import id.homebase.api.client.drives.files.TransferStatus
import id.homebase.api.common.OdinId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MessageDeliveryTest {

    private var server: suspend () -> List<RecipientTransferHistoryEntry> = { emptyList() }
    private var send: suspend (List<RecipientTransferHistoryEntry>) -> Set<OdinId> = { sent -> sent.map { OdinId(it.recipient) }.toSet() }
    private val failures = mutableListOf<SendAgainFailure>()
    private val delivery = MessageDelivery(
        readHistory = { server() },
        sendsToRetry = { history -> history.filter { it.hasFailed } },
        send = { send(it) },
        onFailure = { failures += it },
    )

    private val state get() = delivery.state.value
    private val toRetry get() = state.toRetry.map { it.recipient }

    @Test
    fun aSecondStartWhileSendingAgainSendsNothing() = runTest {
        serverSays(failed("bob.test"))
        delivery.load()
        val answer = CompletableDeferred<Set<OdinId>>()
        var sends = 0
        send = { sends++; answer.await() }

        val first = launch { delivery.sendAgain() }
        runCurrent()
        delivery.load()
        assertTrue(state.isSendingAgain)
        delivery.sendAgain()
        answer.complete(setOf(OdinId("bob.test")))
        first.join()

        assertEquals(1, sends)
        assertFalse(state.isSendingAgain)
    }

    @Test
    fun aFailedReadAfterTheSendDoesNotOfferItAgain() = runTest {
        serverSays(failed("bob.test"))
        delivery.load()
        server = { error("offline") }

        delivery.sendAgain()

        assertEquals(emptyList(), toRetry)
        assertTrue(state.history.single().isInOutbox)
        assertTrue(state.loadFailed)
    }

    @Test
    fun aSendThatBreaksOffOffersOnlyThoseTheServerStillHasAsFailed() = runTest {
        serverSays(failed("bob.test"), failed("carol.test"))
        delivery.load()
        send = {
            serverSays(waiting("bob.test"), failed("carol.test"))
            error("timed out")
        }

        delivery.sendAgain()

        assertEquals(listOf("carol.test"), toRetry)
        assertTrue(failures.single() is SendAgainFailure.NotSent)
    }

    @Test
    fun someoneTheServerDidNotQueueIsNamedAndNotGivenTheOldReason() = runTest {
        serverSays(failed("bob.test"))
        delivery.load()
        send = { emptySet() }

        delivery.sendAgain()

        assertEquals(listOf<SendAgainFailure>(SendAgainFailure.NotQueued(listOf(OdinId("bob.test")))), failures)
        assertEquals(listOf("bob.test"), toRetry)
    }

    @Test
    fun eachSendAgainIsFollowedToItsEnd_alsoAfterAnotherStarts() = runTest {
        serverSays(failed("bob.test"), failed("carol.test"))
        delivery.load()
        send = { sent -> serverSays(waiting("bob.test"), waiting("carol.test")); sent.map { OdinId(it.recipient) }.toSet() }
        delivery.sendAgain()
        assertEquals(emptyList(), failures)

        serverSays(failed("bob.test", TransferStatus.RecipientIdentityReturnedAccessDenied), waiting("carol.test"))
        delivery.load()
        delivery.sendAgain()
        serverSays(delivered("bob.test"), failed("carol.test", TransferStatus.SendingServerTooManyAttempts))
        delivery.load()
        delivery.load()

        assertEquals(
            listOf<SendAgainFailure>(
                SendAgainFailure.Refused(TransferStatus.RecipientIdentityReturnedAccessDenied),
                SendAgainFailure.Refused(TransferStatus.SendingServerTooManyAttempts),
            ),
            failures,
        )
    }

    @Test
    fun aReadFromBeforeTheSendIsNotTakenForItsOutcome() = runTest {
        serverSays(failed("bob.test"))
        delivery.load()
        val old = CompletableDeferred<Unit>()
        server = { old.await(); listOf(failed("bob.test")) }
        val slowRead = launch { delivery.load() }
        runCurrent()

        val sending = launch { delivery.sendAgain() }
        runCurrent()
        serverSays(delivered("bob.test"))
        old.complete(Unit)
        slowRead.join()
        sending.join()

        assertEquals(emptyList(), failures)
        assertEquals(emptyList(), toRetry)
    }

    private fun serverSays(vararg entries: RecipientTransferHistoryEntry) {
        server = { entries.toList() }
    }

    private fun failed(recipient: String, status: TransferStatus = TransferStatus.RecipientServerNotResponding) = entry(recipient, status, false)
    private fun waiting(recipient: String) = entry(recipient, TransferStatus.RecipientServerNotResponding, true)
    private fun delivered(recipient: String) = entry(recipient, TransferStatus.Delivered, false)

    private fun entry(recipient: String, status: TransferStatus, isInOutbox: Boolean) =
        RecipientTransferHistoryEntry(recipient = recipient, lastUpdated = 0, latestTransferStatus = status, isInOutbox = isInOutbox)
}
