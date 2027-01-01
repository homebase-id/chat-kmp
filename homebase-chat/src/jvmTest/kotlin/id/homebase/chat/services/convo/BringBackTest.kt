package id.homebase.chat.services.convo

import id.homebase.api.common.OdinId
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.data.chatMessage
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.XorIdUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

class BringsBackTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")
    private val since = Instant.fromEpochMilliseconds(1_000)
    private val oneOnOne = XorIdUtil.getNewXorId(me.domainName, alice.domainName)

    private fun message(atMs: Long = 2_000, from: OdinId? = alice, conversationId: Uuid = oneOnOne, isDeleted: Boolean = false) =
        chatMessage(from, sentAtMs = atMs, conversationId = conversationId, isDeleted = isDeleted)

    private fun archived(message: MessageUiModel = message(), since: Instant? = this.since, live: Boolean = false) =
        bringsBack(ConversationState.Archived, since, message, me, isHeardLive = live)

    private fun deleted(message: MessageUiModel = message(), live: Boolean) =
        bringsBack(ConversationState.Deleted, since, message, me, isHeardLive = live)

    @Test
    fun aMessageAfterTheArchiveUnarchives() = assertTrue(archived())

    @Test
    fun aMessageFromBeforeTheArchiveOrAtItsInstantLeavesItArchived() {
        assertFalse(archived(message(999)), "archiving a thread must stick")
        assertFalse(archived(message(1_000)))
    }

    @Test
    fun aGroupIsUnarchivedToo() = assertTrue(archived(message(conversationId = Uuid.random())))

    @Test
    fun archivedBeforeTheTimeWasKeptOnlyAMessageHeardLiveUnarchives() {
        assertFalse(archived(since = null), "there is nothing to compare with")
        assertTrue(archived(since = null, live = true))
    }

    @Test
    fun heardLiveEveryMessageUnarchives() = assertTrue(archived(message(999), live = true))

    @Test
    fun aMessageAfterTheDeletionBringsTheChatBack() {
        for (live in listOf(true, false)) {
            assertTrue(deleted(live = live))
            assertFalse(deleted(message(999), live), "what was deleted stays deleted")
            assertFalse(deleted(message(1_000), live))
        }
    }

    /** Who wrote it first says where it comes from, not who sent it here. */
    @Test
    fun ourOwnWordsForwardedToUsBringADeletedChatBack() {
        for (live in listOf(true, false)) assertTrue(deleted(message().copy(originalAuthor = me), live))
    }

    @Test
    fun aDeletedGroupStaysAway() {
        for (live in listOf(true, false)) assertFalse(deleted(message(conversationId = Uuid.random()), live))
    }

    @Test
    fun aDeletedMessageLeavesADeletedChatAway() {
        for (live in listOf(true, false)) assertFalse(deleted(message(isDeleted = true), live))
    }

    @Test
    fun ourOwnMessageBringsNothingBack() {
        for (live in listOf(true, false)) {
            assertFalse(archived(message(from = me), live = live))
            for (own in listOf(me, null)) assertFalse(deleted(message(from = own), live))
        }
    }

    @Test
    fun whatThePreviewSkipsBringsNothingBack() {
        val skipped = listOf(
            message().copy(isStatusMessage = true),
            message().copy(dataType = ChatProtocol.ChatMomentMessageDataType),
            message().copy(dataType = ChatProtocol.ChatAgentUiActionMessageDataType),
        )
        for (message in skipped) for (live in listOf(true, false)) {
            assertFalse(archived(message, live = live))
            assertFalse(deleted(message, live))
        }
    }

    @Test
    fun otherStatesAreNeverTouched() {
        for (state in ConversationState.entries - setOf(ConversationState.Archived, ConversationState.Deleted)) for (live in listOf(true, false)) {
            assertFalse(bringsBack(state, since, message(), me, live), "$state must not be flipped to Active")
        }
    }
}

/**
 * A load runs on every sync `Stopped` and on every cold start, re-reading conversation state from the DB each time. If
 * the write never lands, the row still reads `Archived` or `Deleted` on the next pass — ungated, that re-enqueues an
 * outbox row every pass, indefinitely.
 */
class BringBackGateTest {

    private val convoId = Uuid.random()
    private val since = Instant.fromEpochMilliseconds(1_000)

    /** 1 = the pass reached `onBringBackConversation`, which is what enqueues. */
    private fun BringBackGate.coldPass(at: Instant = since): Int =
        if (markFired(convoId, at)) 1 else 0

    @Test
    fun coldPassRepeatedWhileTheWriteNeverLands_enqueuesOnce() {
        val gate = BringBackGate()
        val enqueued = (1..5).sumOf { gate.coldPass() }
        assertEquals(1, enqueued, "a stuck write must not re-enqueue on every sync")
    }

    @Test
    fun archivedOrDeletedAgainStampsANewTime_soTheGateReopens() {
        val gate = BringBackGate()
        gate.coldPass()

        val again = Instant.fromEpochMilliseconds(5_000)
        assertEquals(1, gate.coldPass(again), "a thread put away again must still come back")
        assertEquals(0, gate.coldPass(again))
    }

    @Test
    fun awayForAnUnknownTimeItIsAlwaysAskedFor() {
        val gate = BringBackGate()
        repeat(2) { assertTrue(gate.markFired(convoId, null)) }
    }

    @Test
    fun conversationsAreGatedIndependently() {
        val gate = BringBackGate()
        assertTrue(gate.markFired(convoId, since))
        assertTrue(gate.markFired(Uuid.random(), since))
    }
}
