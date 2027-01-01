package id.homebase.chat.services.convo

import id.homebase.chat.data.ConversationUiModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.uuid.Uuid

/**
 * The chat list, which several threads change: a list or row read earlier and put back would undo what another changed
 * since, so the only way to change it is a step on it as it then is. A step can run more than once: no side effects in it.
 */
internal class ConversationListState {
    private val state = MutableStateFlow(ConversationsData(dataReady = false))

    val flow: StateFlow<ConversationsData> = state.asStateFlow()
    val now: ConversationsData get() = state.value

    /** The list as one step found it and as that step left it. */
    class Change(val before: ConversationsData, val after: ConversationsData)

    fun change(step: (ConversationsData) -> ConversationsData): Change {
        lateinit var change: Change
        state.update { before -> step(before).also { change = Change(before, it) } }
        return change
    }

    /** Changes nothing when the row isn't there. */
    fun changeRow(id: Uuid, step: (ConversationUiModel) -> ConversationUiModel): Change = change { list ->
        val index = list.items.indexOfFirst { it.id == id }
        if (index < 0) return@change list
        val row = step(list.items[index])
        if (row == list.items[index]) list else list.copy(items = list.items.toMutableList().apply { this[index] = row })
    }

    fun insert(row: ConversationUiModel): Change = change { it.withInserted(row) }

    fun remove(id: Uuid): Change = change { list -> list.copy(items = list.items.filterNot { it.id == id }) }

    fun sortNewestFirst(): Change = change { list -> list.copy(items = list.items.sortedByDescending { it.latestMessageTimestamp }) }

    fun clear() {
        state.value = ConversationsData(dataReady = false)
    }
}

internal fun ConversationsData.row(id: Uuid): ConversationUiModel? = items.firstOrNull { it.id == id }
