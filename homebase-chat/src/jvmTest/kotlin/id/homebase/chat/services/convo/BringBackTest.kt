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

    /** The rule's answer, which is the same heard live and not. */
    private fun comesBack(state: ConversationState, message: MessageUiModel): Boolean {
        val (live, later) = listOf(true, false).map { bringsBack(state, since, message, me, isHeardLive = it) }
        assertEquals(live, later, "heard live, and not")
        return live
    }

    private fun archived(message: MessageUiModel = message()) = comesBack(ConversationState.Archived, message)

    private fun deleted(message: MessageUiModel = message()) = comesBack(ConversationState.Deleted, message)

    @Test
    fun aMessageAfterTheArchiveUnarchives() = assertTrue(archived())

    /** A reaction, an edit or a read time arrives as the whole message, which came when it came. */
    @Test
    fun aMessageFromBeforeTheArchiveOrAtItsInstantLeavesItArchived() {
        assertFalse(archived(message(999)), "archiving a thread must stick")
        assertFalse(archived(message(1_000)))
        assertFalse(archived(message(999).copy(isEdited = true, modified = Instant.fromEpochMilliseconds(2_000))))
    }

    @Test
    fun whenItArrivedCountsNotWhenItWasWritten() {
        assertTrue(archived(message(999).copy(created = Instant.fromEpochMilliseconds(2_000))))
        assertFalse(archived(message(2_000).copy(created = Instant.fromEpochMilliseconds(999))))
    }

    @Test
    fun aGroupIsUnarchivedToo() = assertTrue(archived(message(conversationId = Uuid.random())))

    @Test
    fun archivedBeforeTheTimeWasKeptOnlyAMessageHeardLiveUnarchives() {
        fun archived(message: MessageUiModel = message(), live: Boolean = true) =
            bringsBack(ConversationState.Archived, since = null, message, me, isHeardLive = live)
        assertFalse(archived(live = false), "there is nothing to compare with")
        assertTrue(archived())
        assertFalse(archived(message(from = me)))
        assertFalse(archived(message(isDeleted = true)))
    }

    @Test
    fun aMessageAfterTheDeletionBringsTheChatBack() {
        assertTrue(deleted())
        assertFalse(deleted(message(999)), "what was deleted stays deleted")
        assertFalse(deleted(message(1_000)))
    }

    /** Who wrote it first says where it comes from, not who sent it here. */
    @Test
    fun ourOwnWordsForwardedToUsBringTheChatBack() {
        for (author in listOf(me, null)) {
            assertTrue(archived(message().copy(originalAuthor = author)))
            assertTrue(deleted(message().copy(originalAuthor = author)))
        }
    }

    @Test
    fun aDeletedGroupStaysAway() = assertFalse(deleted(message(conversationId = Uuid.random())))

    @Test
    fun aDeletedMessageBringsNothingBack() {
        assertFalse(archived(message(isDeleted = true)))
        assertFalse(deleted(message(isDeleted = true)))
    }

    @Test
    fun ourOwnMessageBringsNothingBack() {
        // Our server writes no author on what we send.
        for (own in listOf(message(from = me), message(from = me).copy(originalAuthor = null), message(from = null))) {
            assertFalse(archived(own))
            assertFalse(deleted(own))
        }
    }

    @Test
    fun whatThePreviewSkipsBringsNothingBack() {
        val skipped = listOf(
            message().copy(isStatusMessage = true),
            message().copy(dataType = ChatProtocol.ChatMomentMessageDataType),
            message().copy(dataType = ChatProtocol.ChatAgentUiActionMessageDataType),
        )
        for (message in skipped) {
            assertFalse(archived(message))
            assertFalse(deleted(message))
        }
    }

    @Test
    fun otherStatesAreNeverTouched() {
        for (state in ConversationState.entries - setOf(ConversationState.Archived, ConversationState.Deleted)) {
            assertFalse(comesBack(state, message()), "$state must not be flipped to Active")
        }
    }
}
