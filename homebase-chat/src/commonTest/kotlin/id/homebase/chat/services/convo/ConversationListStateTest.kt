package id.homebase.chat.services.convo

import id.homebase.chat.data.ConversationUiModel
import id.homebase.core.avatars.ConversationAvatarModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Instant
import kotlin.uuid.Uuid

class ConversationListStateTest {

    private fun row(latestMs: Long = 0) = ConversationUiModel(
        id = Uuid.random(),
        name = "",
        latestMessageTimestamp = Instant.fromEpochMilliseconds(latestMs),
        avatarInitials = "",
        avatarTiny = null,
        lastRead = Instant.fromEpochMilliseconds(0),
        avatarModel = ConversationAvatarModel(type = ConversationAvatarModel.Type.GroupFallback),
        admins = emptySet(),
    )

    private val first = row(latestMs = 1)
    private val second = row(latestMs = 2)
    private val list = ConversationListState().apply {
        insert(first)
        insert(second)
    }

    private fun assertChanged(change: ConversationListState.Change, before: ConversationsData, items: List<ConversationUiModel>) {
        assertEquals(before, change.before)
        assertEquals(items, change.after.items)
        assertEquals(change.after, list.now)
        assertEquals(list.now, list.flow.value)
    }

    @Test
    fun startsEmptyAndNotReady() = assertEquals(ConversationsData(dataReady = false), ConversationListState().now)

    @Test
    fun aChangeGivesTheListBeforeAndAfterIt() {
        val before = list.now
        val change = list.change { it.copy(dataReady = true) }
        assertChanged(change, before, listOf(first, second))
        assertEquals(true, list.now.dataReady)
    }

    @Test
    fun aStepThatIsOvertakenRunsAgainOnTheListAsItThenIs() {
        var runs = 0
        val change = list.changeRow(first.id) {
            if (runs++ == 0) list.changeRow(first.id) { row -> row.copy(dirty = true) }
            it.copy(unreadCount = it.unreadCount + 1)
        }
        assertEquals(2, runs)
        assertEquals(first.copy(dirty = true), change.before.row(first.id))
        assertEquals(first.copy(dirty = true, unreadCount = 1), change.after.row(first.id))
        assertEquals(change.after, list.now)
    }

    @Test
    fun changingARowLeavesTheOthers() {
        val before = list.now
        assertChanged(list.changeRow(second.id) { it.copy(unreadCount = 3) }, before, listOf(first, second.copy(unreadCount = 3)))
    }

    @Test
    fun aRowThatIsntThereChangesNothing() {
        val before = list.now
        val missing = row()
        assertNull(before.row(missing.id))
        assertChanged(list.changeRow(missing.id) { error("no row to change") }, before, before.items)
        assertChanged(list.remove(missing.id), before, before.items)
        assertSame(before, list.now)
    }

    @Test
    fun insertingAddsARowOnce() {
        val before = list.now
        val third = row()
        assertChanged(list.insert(third), before, listOf(first, second, third))
        val withThird = list.now
        assertChanged(list.insert(third.copy(unreadCount = 1)), withThird, listOf(first, second, third))
    }

    @Test
    fun removingTakesTheRowOut() {
        val before = list.now
        assertChanged(list.remove(first.id), before, listOf(second))
    }

    @Test
    fun sortingPutsTheNewestFirst() {
        val before = list.now
        assertChanged(list.sortNewestFirst(), before, listOf(second, first))
    }

    @Test
    fun clearingStartsOver() {
        list.change { it.copy(dataReady = true) }
        list.clear()
        assertEquals(ConversationsData(dataReady = false), list.now)
    }
}
