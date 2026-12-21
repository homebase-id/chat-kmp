package id.homebase.core.notifications

import id.homebase.notifshared.MOMENT_COMMENT_TAG_SENTINEL
import id.homebase.notifshared.isMomentsPush
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/**
 * A Moments push rides on the chat appId: a post sets typeId == tagId == momentId, a comment sets
 * tagId == [MOMENT_COMMENT_TAG_SENTINEL]. A chat message's conversationId/messageId are neither.
 */
class MomentsTapTest {

    private val moment = Uuid.random().toString()

    @Test
    fun post_isMoments() = assertTrue(isMomentsPush(moment, moment))

    @Test
    fun comment_isMoments() = assertTrue(isMomentsPush(moment, MOMENT_COMMENT_TAG_SENTINEL))

    @Test
    fun chatMessage_isNotMoments() =
        assertFalse(isMomentsPush(Uuid.random().toString(), Uuid.random().toString()))

    @Test
    fun ambientChatTapWithBlankTagId_isNotMoments() = assertFalse(isMomentsPush(moment, ""))

    @Test
    fun blankTypeId_isNotMoments() {
        assertFalse(isMomentsPush("", MOMENT_COMMENT_TAG_SENTINEL))
        assertFalse(isMomentsPush("   ", "   "))
    }
}
