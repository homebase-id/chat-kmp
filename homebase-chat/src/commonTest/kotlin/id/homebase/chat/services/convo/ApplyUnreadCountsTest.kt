package id.homebase.chat.services.convo

import id.homebase.chat.data.ConversationUiModel
import id.homebase.core.avatars.ConversationAvatarModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlin.uuid.Uuid

class ApplyUnreadCountsTest {

    private fun group(lastReadMs: Long, unreadCount: Int, unreadMentionCount: Int = 0) = ConversationUiModel(
        id = Uuid.random(),
        name = "",
        lastMessage = "",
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

    @Test
    fun lastReadMovedDuringRecount_keepsItsOwnCounts() {
        // Read while the recount was suspended: the read already set the counts to 0.
        val convo = group(lastReadMs = 2_000L, unreadCount = 0)

        val result = applyUnreadCounts(
            items = listOf(convo),
            lastReadAtQuery = mapOf(convo.id to Instant.fromEpochMilliseconds(1_000L)),
            unreadMap = mapOf(convo.id to 1),
            mentionMap = mapOf(convo.id to 1),
            trigger = "test",
        ).single()

        assertEquals(0, result.unreadCount)
        assertEquals(0, result.unreadMentionCount)
    }

    @Test
    fun lastReadUnchanged_takesTheCountedValues() {
        val counted = group(lastReadMs = 1_000L, unreadCount = 0)
        val missing = group(lastReadMs = 1_000L, unreadCount = 3, unreadMentionCount = 1)

        val result = applyUnreadCounts(
            items = listOf(counted, missing),
            lastReadAtQuery = mapOf(counted.id to counted.lastRead, missing.id to missing.lastRead),
            unreadMap = mapOf(counted.id to 2),
            mentionMap = mapOf(counted.id to 1),
            trigger = "test",
        )

        assertEquals(2, result[0].unreadCount)
        assertEquals(1, result[0].unreadMentionCount)
        assertEquals(0, result[1].unreadCount)
        assertEquals(0, result[1].unreadMentionCount)
    }

    @Test
    fun conversationAddedDuringRecount_keepsItsOwnCounts() {
        val added = group(lastReadMs = 1_000L, unreadCount = 1)

        val result = applyUnreadCounts(
            items = listOf(added),
            lastReadAtQuery = emptyMap(),
            unreadMap = emptyMap(),
            mentionMap = emptyMap(),
            trigger = "test",
        ).single()

        assertEquals(1, result.unreadCount)
    }
}
