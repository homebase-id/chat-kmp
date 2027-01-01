package id.homebase.chat.services.convo

import id.homebase.chat.data.ConversationUiModel
import id.homebase.core.avatars.ConversationAvatarModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

class ApplyUnreadCountsTest {

    private fun group(lastReadMs: Long, unreadCount: Int, unreadMentionCount: Int = 0) = ConversationUiModel(
        id = Uuid.random(),
        name = "",
        latestMessageTimestamp = Instant.fromEpochMilliseconds(2_000L),
        unreadCount = unreadCount,
        unreadMentionCount = unreadMentionCount,
        avatarInitials = "",
        avatarTiny = null,
        lastRead = Instant.fromEpochMilliseconds(lastReadMs),
        isGroup = true,
        avatarModel = ConversationAvatarModel(type = ConversationAvatarModel.Type.GroupFallback),
        admins = emptySet(),
    )

    /** What a count that found [count] and [mentions] for the row as it [was] makes of it [now]. */
    private fun counted(was: ConversationUiModel?, now: ConversationUiModel, count: Int?, mentions: Int?) =
        withCounted(was, now, counted = (was ?: now).withUnreadCounts(count, mentions, trigger = "test"))

    private fun assertKeepsItsOwn(was: ConversationUiModel?, now: ConversationUiModel) {
        val result = counted(was, now, count = 7, mentions = 1)
        assertEquals(now, result.merged)
        assertTrue(result.countAgain)
    }

    @Test
    fun whatItCountsFromChangedDuringTheCount_keepsItsOwnAndIsToBeCountedAgain() {
        val was = group(lastReadMs = 1_000L, unreadCount = 1)
        assertKeepsItsOwn(was, now = was.copy(lastRead = Instant.fromEpochMilliseconds(2_000L), unreadCount = 0))
        assertKeepsItsOwn(was, now = was.copy(latestMessageTimestamp = Instant.fromEpochMilliseconds(3_000L), unreadCount = 2))
        assertKeepsItsOwn(was, now = was.copy(unreadCount = 2))
    }

    @Test
    fun conversationAddedDuringTheCount_keepsItsOwnAndIsToBeCountedAgain() =
        assertKeepsItsOwn(was = null, now = group(lastReadMs = 1_000L, unreadCount = 1))

    @Test
    fun anythingElseChangedDuringTheCount_takesTheCountedValues() {
        val was = group(lastReadMs = 1_000L, unreadCount = 0)
        val renamed = was.copy(name = "new name", dirty = true)
        val result = counted(was, renamed, count = 2, mentions = 1)
        assertEquals(renamed.copy(unreadCount = 2, unreadMentionCount = 1), result.merged)
        assertFalse(result.countAgain)
    }

    @Test
    fun countedAsItWas_takesTheCountedValues() {
        val one = group(lastReadMs = 1_000L, unreadCount = 0)
        assertEquals(one.copy(unreadCount = 2, unreadMentionCount = 1), counted(one, one, count = 2, mentions = 1).merged)

        val missing = group(lastReadMs = 1_000L, unreadCount = 3, unreadMentionCount = 1)
        assertEquals(missing.copy(unreadCount = 0, unreadMentionCount = 0), counted(missing, missing, count = null, mentions = null).merged)
    }
}
