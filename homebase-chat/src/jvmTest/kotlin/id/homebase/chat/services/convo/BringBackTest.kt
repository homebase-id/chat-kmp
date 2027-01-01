package id.homebase.chat.services.convo

import id.homebase.api.common.OdinId
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.data.chatMessage
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.XorIdUtil
import kotlin.test.Test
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
    fun aMessageAfterTheArchiveUnarchives() {
        for (live in listOf(true, false)) assertTrue(archived(live = live))
    }

    /** A reaction, an edit or a read time arrives as the whole message, which came when it came. */
    @Test
    fun aMessageFromBeforeTheArchiveOrAtItsInstantLeavesItArchived() {
        for (live in listOf(true, false)) {
            assertFalse(archived(message(999), live = live), "archiving a thread must stick")
            assertFalse(archived(message(1_000), live = live))
            assertFalse(archived(message(999).copy(isEdited = true, modified = Instant.fromEpochMilliseconds(2_000)), live = live))
        }
    }

    @Test
    fun whenItArrivedCountsNotWhenItWasWritten() {
        for (live in listOf(true, false)) {
            assertTrue(archived(message().copy(userDate = Instant.fromEpochMilliseconds(999), sqlUserDate = Instant.fromEpochMilliseconds(999)), live = live))
            assertFalse(archived(message(999).copy(userDate = Instant.fromEpochMilliseconds(2_000), sqlUserDate = Instant.fromEpochMilliseconds(2_000)), live = live))
        }
    }

    @Test
    fun aGroupIsUnarchivedToo() = assertTrue(archived(message(conversationId = Uuid.random())))

    @Test
    fun archivedBeforeTheTimeWasKeptOnlyAMessageHeardLiveUnarchives() {
        assertFalse(archived(since = null), "there is nothing to compare with")
        assertTrue(archived(since = null, live = true))
        assertFalse(archived(message(from = me), since = null, live = true))
        assertFalse(archived(message(isDeleted = true), since = null, live = true))
    }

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
    fun ourOwnWordsForwardedToUsBringTheChatBack() {
        for (live in listOf(true, false)) for (author in listOf(me, null)) {
            assertTrue(archived(message().copy(originalAuthor = author), live = live))
            assertTrue(deleted(message().copy(originalAuthor = author), live))
        }
    }

    @Test
    fun aDeletedGroupStaysAway() {
        for (live in listOf(true, false)) assertFalse(deleted(message(conversationId = Uuid.random()), live))
    }

    @Test
    fun aDeletedMessageBringsNothingBack() {
        for (live in listOf(true, false)) {
            assertFalse(archived(message(isDeleted = true), live = live))
            assertFalse(deleted(message(isDeleted = true), live))
        }
    }

    @Test
    fun ourOwnMessageBringsNothingBack() {
        for (live in listOf(true, false)) {
            // Our server writes no author on what we send.
            for (own in listOf(message(from = me), message(from = me).copy(originalAuthor = null), message(from = null))) {
                assertFalse(archived(own, live = live))
                assertFalse(deleted(own, live))
            }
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
