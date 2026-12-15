package id.homebase.core.notifications

import id.homebase.notifshared.MOMENT_COMMENT_TAG_SENTINEL
import id.homebase.notifshared.isMomentsPush
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

// Pushes from people still on the old Moments app ride on the chat appId and must not be taken for chat messages.
class MomentsPushTest {

    private val moment = Uuid.random()

    @Test
    fun aMomentPostOrCommentIsNotAChatMessage() {
        assertEquals(true, isMomentsPush(moment.toString(), moment.toString()))
        assertEquals(true, isMomentsPush(moment.toString(), MOMENT_COMMENT_TAG_SENTINEL))
        assertEquals(false, isMomentsPush(Uuid.random().toString(), Uuid.random().toString()))
        assertEquals(false, isMomentsPush("", MOMENT_COMMENT_TAG_SENTINEL))
    }
}
