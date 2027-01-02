package id.homebase.chat.services.convo

import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.conversation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class ApplyUnreadCountsTest {

    private fun group(unreadCount: Int, unreadMentionCount: Int = 0) =
        conversation(lastReadMs = 1_000, latestMs = 2_000, isGroup = true).copy(unreadCount = unreadCount, unreadMentionCount = unreadMentionCount)

    /** What a count that found [count] and [mentions] for the row as it [was] makes of it [now]. */
    private fun counted(was: ConversationUiModel, now: ConversationUiModel, count: Int, mentions: Int) =
        withCounted(was, now, counted = was.withUnreadCounts(count, mentions))

    @Test
    fun readOrCountedDuringTheCount_keepsItsOwn() {
        val was = group(unreadCount = 1)
        for (now in listOf(
            was.copy(lastRead = Instant.fromEpochMilliseconds(2_000L), unreadCount = 0),
            was.copy(lastRead = Instant.fromEpochMilliseconds(2_000L), latestMessageTimestamp = Instant.fromEpochMilliseconds(3_000L)),
            was.copy(unreadCount = 2),
        )) {
            assertEquals(now, counted(was, now, count = 7, mentions = 1))
            assertFalse(now.isAsCounted(was))
        }
    }

    @Test
    fun gotAMessageDuringTheCount_takesTheLarger() {
        val was = group(unreadCount = 1)
        val now = was.copy(latestMessageTimestamp = Instant.fromEpochMilliseconds(3_000L), unreadCount = 2, unreadMentionCount = 1)
        assertEquals(now.copy(unreadCount = 7), counted(was, now, count = 7, mentions = 0))
        assertEquals(now.copy(unreadMentionCount = 2), counted(was, now.copy(unreadMentionCount = 2), count = 1, mentions = 1))
        assertFalse(now.isAsCounted(was))
    }

    @Test
    fun conversationAddedDuringTheCount_isNotCounted() = assertFalse(group(unreadCount = 1).isAsCounted(null))

    @Test
    fun anythingElseChangedDuringTheCount_takesTheCountedValues() {
        val was = group(unreadCount = 0)
        val renamed = was.copy(name = "new name", dirty = true)
        assertEquals(renamed.copy(unreadCount = 2, unreadMentionCount = 1), counted(was, renamed, count = 2, mentions = 1))
        assertTrue(renamed.isAsCounted(was))
    }

    @Test
    fun countedAsItWas_takesTheCountedValues() {
        val one = group(unreadCount = 0)
        assertEquals(one.copy(unreadCount = 2, unreadMentionCount = 1), counted(one, one, count = 2, mentions = 1))

        val missing = group(unreadCount = 3, unreadMentionCount = 1)
        assertEquals(missing.copy(unreadCount = 0, unreadMentionCount = 0), counted(missing, missing, count = 0, mentions = 0))
    }
}
