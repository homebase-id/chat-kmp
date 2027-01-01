package id.homebase.chat.services.convo

import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.uuid.Uuid

/**
 * The chat list, which several threads change: a list or row read earlier and put back would undo what another changed
 * since, so the only way to change it is a step on it as it then is. A step can run more than once: no side effects in it.
 *
 * A chat being deleted has no row, whatever a step puts in, until its file says it is deleted or it is started again.
 */
internal class ConversationListState {
    private val state = MutableStateFlow(ConversationsData(dataReady = false))

    val flow: StateFlow<ConversationsData> = state.asStateFlow()
    val now: ConversationsData get() = state.value

    /** The list as one step found it and as that step left it. The unread numbers [toCount] may be wrong after a [refresh]. */
    class Change(val before: ConversationsData, val after: ConversationsData, val toCount: List<Uuid> = emptyList())

    fun change(step: (ConversationsData) -> ConversationsData): Change = change({ it }, step)

    private fun change(beingDeleted: (Set<Uuid>) -> Set<Uuid>, step: (ConversationsData) -> ConversationsData): Change {
        lateinit var change: Change
        state.update { before -> step(before).keepingOut(beingDeleted(before.beingDeleted)).also { change = Change(before, it) } }
        return change
    }

    /**
     * Puts what [read] finds in the rows, by id, in the list. That is only as new as the moment the read began: [merge] gets
     * the row as it then was, null when it wasn't there, as it now is, and as read. One added meanwhile stays, one taken out
     * meanwhile stays away. When it [readsAll] chats, one that was there and isn't found goes: its file is gone.
     */
    suspend fun refresh(
        read: suspend (Map<Uuid, ConversationUiModel>) -> Map<Uuid, ConversationUiModel>,
        readsAll: Boolean = false,
        finish: (ConversationsData) -> ConversationsData,
        merge: (was: ConversationUiModel?, now: ConversationUiModel, read: ConversationUiModel) -> MergedRow,
    ): Change {
        val known = now.items.associateBy { it.id }
        val found = read(known)
        lateinit var toCount: List<Uuid>
        val change = change { list ->
            val here = list.items.associateBy { it.id }
            val count = mutableListOf<Uuid>()
            val rows = (if (readsAll) found.keys + here.keys else here.keys).mapNotNull { id ->
                val row = here[id]
                val new = found[id]
                when {
                    row == null -> new?.takeUnless { id in known || list.keepsOut(it) }
                    new != null -> merge(known[id], row, new).also { if (it.countAgain) count += id }.merged
                    id in known -> row.takeUnless { readsAll }
                    else -> row.also { count += id }
                }
            }
            toCount = count
            finish(list.copy(items = rows))
        }
        return Change(change.before, change.after, toCount)
    }

    /** Changes nothing when the row isn't there. */
    fun changeRow(id: Uuid, step: (ConversationUiModel) -> ConversationUiModel): Change = change { it.withChangedRow(id, step) }

    /** A row that is there already gets [ifThere] instead. */
    fun insert(row: ConversationUiModel, ifThere: (ConversationUiModel) -> ConversationUiModel = { it }): Change = change { list ->
        if (list.row(row.id) == null) list.withInserted(row) else list.withChangedRow(row.id, ifThere)
    }

    fun remove(id: Uuid): Change = change { list -> list.copy(items = list.items.filterNot { it.id == id }) }

    fun delete(id: Uuid): Change = change({ it + id }) { it }

    fun startAgain(id: Uuid): Change = change({ it - id }) { it }

    fun sortNewestFirst(): Change = change { list -> list.copy(items = list.items.sortedByDescending { it.latestMessageTimestamp }) }

    fun clear() {
        state.value = ConversationsData(dataReady = false)
    }

    private fun ConversationsData.withChangedRow(id: Uuid, step: (ConversationUiModel) -> ConversationUiModel): ConversationsData {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return this
        val row = step(items[index])
        return if (row == items[index]) this else copy(items = items.toMutableList().apply { this[index] = row })
    }

    private fun ConversationsData.keepingOut(ids: Set<Uuid>): ConversationsData {
        if (items.none { it.id in ids }) return if (ids == beingDeleted) this else copy(beingDeleted = ids)
        val known = copy(beingDeleted = ids)
        val rows = items.filterNot(known::keepsOut)
        return known.copy(items = rows, beingDeleted = ids - rows.mapTo(HashSet()) { it.id })
    }
}

/** A row with what was read for it. [countAgain]: its unread number may not be right, and only a new count can say. */
internal class MergedRow(val merged: ConversationUiModel, val countAgain: Boolean = false)

/** [row] is of a chat being deleted, and doesn't say that it is deleted by now. */
internal fun ConversationsData.keepsOut(row: ConversationUiModel): Boolean =
    row.id in beingDeleted && row.conversationState != ConversationState.Deleted

internal fun ConversationsData.row(id: Uuid): ConversationUiModel? = items.firstOrNull { it.id == id }
