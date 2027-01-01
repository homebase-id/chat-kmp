package id.homebase.chat.services.convo

import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.conversation
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.uuid.Uuid

class ConversationListStateTest {

    private val first = conversation(latestMs = 1)
    private val second = conversation(latestMs = 2)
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
        val missing = conversation()
        assertNull(before.row(missing.id))
        assertChanged(list.changeRow(missing.id) { error("no row to change") }, before, before.items)
        assertChanged(list.remove(missing.id), before, before.items)
        assertSame(before, list.now)
    }

    @Test
    fun insertingAddsARowOnce() {
        val before = list.now
        val third = conversation()
        assertChanged(list.insert(third), before, listOf(first, second, third))
        val withThird = list.now
        assertChanged(list.insert(third.copy(unreadCount = 1)), withThird, listOf(first, second, third))
    }

    @Test
    fun insertingARowThatIsThereChangesItInstead() {
        val before = list.now
        val change = list.insert(first.copy(name = "new")) { it.copy(unreadCount = 1) }
        assertChanged(change, before, listOf(first.copy(unreadCount = 1), second))
    }

    @Test
    fun aRowRemovedWhileItsInsertChangesItIsInserted() {
        var runs = 0
        val new = first.copy(name = "new")
        val change = list.insert(new) {
            if (runs++ == 0) list.remove(first.id)
            it.copy(unreadCount = 1)
        }
        assertEquals(1, runs)
        assertNull(change.before.row(first.id))
        assertEquals(listOf(second, new), change.after.items)
        assertEquals(change.after, list.now)
    }

    @Test
    fun removingTakesTheRowOut() {
        val before = list.now
        assertChanged(list.remove(first.id), before, listOf(second))
    }

    private fun saysDeleted(row: ConversationUiModel) = row.copy(conversationState = ConversationState.Deleted)

    @Test
    fun aChatBeingDeletedHasNoRowWhateverIsPutIn() {
        assertChanged(list.delete(first.id), list.now.copy(beingDeleted = emptySet(), items = listOf(first, second)), listOf(second))
        val without = list.now
        assertChanged(list.insert(first), without, listOf(second))
        // As a load does: a new list, which knows nothing of the deletion.
        assertChanged(list.change { ConversationsData(items = listOf(first, second)) }, without, listOf(second))
        assertChanged(list.insert(first), list.now, listOf(second))
    }

    @Test
    fun aStepThatChangesNothingLeavesTheListAsItWasWhileAChatIsBeingDeleted() {
        list.delete(first.id)
        val before = list.now
        assertSame(before, list.changeRow(second.id) { it }.after)
        assertSame(before, list.now)
    }

    @Test
    fun aChatDeletedWhileItsInsertChangesItStaysAway() {
        var runs = 0
        val change = list.insert(first.copy(name = "new")) {
            if (runs++ == 0) list.delete(first.id)
            it.copy(unreadCount = 1)
        }
        assertEquals(1, runs)
        assertNull(change.before.row(first.id))
        assertEquals(listOf(second), change.after.items)
        assertEquals(change.after, list.now)
    }

    @Test
    fun aChatNotInTheListDeletedWhileItIsPutInStaysAway() {
        val third = conversation()
        var runs = 0
        list.change {
            if (runs++ == 0) list.delete(third.id)
            it.copy(items = it.items + third)
        }
        assertEquals(2, runs)
        assertEquals(listOf(first, second), list.now.items)
    }

    @Test
    fun onceItsFileSaysDeletedTheFileDecides() {
        list.delete(first.id)
        val without = list.now
        assertChanged(list.insert(saysDeleted(first)), without, listOf(second, saysDeleted(first)))
        list.insert(first) { first }
        assertEquals(listOf(second, first), list.now.items)
    }

    @Test
    fun deletingOneThatSaysItIsDeletedKeepsNothingOut() {
        list.changeRow(first.id, ::saysDeleted)
        list.delete(first.id)
        list.insert(first) { first }
        assertEquals(listOf(first, second), list.now.items)
    }

    @Test
    fun startedAgainItsRowCanBePutIn() {
        list.delete(first.id)
        list.delete(second.id)
        list.startAgain(first.id)
        list.insert(first)
        list.insert(second)
        assertEquals(listOf(first), list.now.items)
    }

    @Test
    fun sortingPutsTheNewestFirst() {
        val before = list.now
        assertChanged(list.sortNewestFirst(), before, listOf(second, first))
    }

    @Test
    fun clearingStartsOver() {
        list.change { it.copy(dataReady = true) }
        list.delete(first.id)
        list.clear()
        assertEquals(ConversationsData(dataReady = false), list.now)
        list.insert(first)
        assertEquals(listOf(first), list.now.items)
    }

    /** The rows a refresh merged, each as it was when the read began. */
    private val merged = mutableMapOf<Uuid, ConversationUiModel?>()

    /** A refresh that finds [read], while [meanwhile] happens. */
    private suspend fun refresh(vararg read: ConversationUiModel, readsAll: Boolean = false, meanwhile: () -> Unit = {}) = list.refresh(
        read = {
            meanwhile()
            read.associateBy { it.id }
        },
        readsAll = readsAll,
        finish = { it.copy(dataReady = true) },
        merge = { was, now, new ->
            merged[now.id] = was
            MergedRow(now.copy(name = "${now.name}+${new.name}"), countAgain = new.dirty)
        },
    )

    @Test
    fun aRefreshMergesWhatItReadWithTheRowAsItWasAndAsItIs() = runTest {
        val change = refresh(second.copy(name = "read"), first.copy(name = "read", dirty = true)) {
            list.changeRow(first.id) { it.copy(name = "changed") }
        }
        assertEquals(mapOf<Uuid, ConversationUiModel?>(first.id to first, second.id to second), merged)
        assertEquals(listOf(first.copy(name = "changed+read"), second.copy(name = "${second.name}+read")), change.after.items)
        assertEquals(listOf(first.id), change.toCount)
        assertEquals(change.after, list.now)
        assertEquals(true, list.now.dataReady)
    }

    @Test
    fun aRowAddedDuringARefreshStaysAndIsToBeCounted() = runTest {
        val added = conversation()
        for (readsAll in listOf(false, true)) {
            list.remove(added.id)
            val change = refresh(first, second, readsAll = readsAll) { list.insert(added) }
            assertEquals(added, change.after.row(added.id))
            assertEquals(listOf(added.id), change.toCount)
        }
    }

    @Test
    fun aRowTakenOutOrDeletedDuringARefreshStaysAway() = runTest {
        val change = refresh(first, second, readsAll = true) {
            list.remove(first.id)
            list.delete(second.id)
        }
        assertEquals(emptyList(), change.after.items)
    }

    @Test
    fun aRowThatIsNotReadGoesOnlyWhenAllAreRead() = runTest {
        assertEquals(listOf(first.id, second.id), refresh(second).after.items.map { it.id })
        assertEquals(listOf(second.id), refresh(second, readsAll = true).after.items.map { it.id })
    }

    @Test
    fun readingAllAddsTheNewOnesInTheOrderReadButNoneBeingDeleted() = runTest {
        val (third, fourth, deleted) = List(3) { conversation() }
        list.delete(deleted.id)
        val change = refresh(fourth, second, deleted, third, first, readsAll = true) { list.insert(third) }
        assertEquals(listOf(fourth.id, second.id, third.id, first.id), change.after.items.map { it.id })
        assertEquals(fourth, change.after.row(fourth.id))
        assertEquals(setOf(second.id, third.id, first.id), merged.keys)
        assertNull(merged[third.id])
    }
}
