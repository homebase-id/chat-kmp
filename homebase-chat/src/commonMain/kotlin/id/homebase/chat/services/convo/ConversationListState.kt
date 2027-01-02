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

    /** The list as one step found it and as that step left it. */
    class Change(val before: ConversationsData, val after: ConversationsData)

    fun change(step: (ConversationsData) -> ConversationsData): Change = change({ it }, step)

    private fun change(beingDeleted: (Set<Uuid>) -> Set<Uuid>, step: (ConversationsData) -> ConversationsData): Change {
        lateinit var change: Change
        state.update { before -> step(before).keepingOut(beingDeleted(before.beingDeleted)).also { change = Change(before, it) } }
        return change
    }

    /**
     * Puts the rows [read] returns, by id, in the list: every one it was given that still exists, and the new ones. They are
     * only as new as the moment the read began, so one that is there is [merge]d, given as it then was, as it is and as read;
     * one added since, or changed by its file, stays though it wasn't found, and one taken out since stays away.
     */
    suspend fun refresh(
        read: suspend (Map<Uuid, ConversationUiModel>) -> Map<Uuid, ConversationUiModel>,
        finish: (ConversationsData) -> ConversationsData,
        merge: (was: ConversationUiModel, now: ConversationUiModel, read: ConversationUiModel) -> ConversationUiModel,
    ): Change {
        val known = now.items.associateBy { it.id }
        val found = read(known)
        return change { list ->
            val here = list.items.associateBy { it.id }
            finish(list.copy(items = (here.keys + found.keys).mapNotNull { id ->
                val row = here[id]
                val new = found[id]
                when {
                    row == null -> new.takeUnless { id in known }
                    new == null -> row.takeUnless { known[id]?.let(it::hasFileOf) == true }
                    else -> merge(known[id] ?: row, row, new)
                }
            }))
        }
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

/** [row] is of a chat being deleted, and doesn't say that it is deleted by now. */
private fun ConversationsData.keepsOut(row: ConversationUiModel): Boolean =
    row.id in beingDeleted && row.conversationState != ConversationState.Deleted

internal fun ConversationsData.row(id: Uuid): ConversationUiModel? = items.firstOrNull { it.id == id }
