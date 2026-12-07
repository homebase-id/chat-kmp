package id.homebase.core.ui.screens.filesync

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

@Immutable
data class FilesyncTrashUiState(
    val isLoading: Boolean = true,
    val loadFailed: Boolean = false,
    val items: List<FilesyncTrashItem> = emptyList(),
    val emptying: FilesyncTotals = FilesyncTotals(),
    val folderNames: Map<Uuid, String> = emptyMap(),
    val selection: FilesyncSelection = FilesyncSelection(),
    val busy: Boolean = false,
    val deleting: FilesyncProgress? = null,
    val keptFolders: List<FilesyncKeptInTrash>? = null,
)

/** A special folder a delete for good left, and the listed item it is in when that isn't itself. */
data class FilesyncKeptInTrash(val folder: FilesyncNode, val within: FilesyncNode?)

sealed interface FilesyncTrashAction {
    data object Refresh : FilesyncTrashAction
    data class ToggleSelected(val nodeId: Uuid) : FilesyncTrashAction
    data object ClearSelection : FilesyncTrashAction
    data class Restore(val nodeIds: Set<Uuid>) : FilesyncTrashAction
    data class DeleteForever(val nodeIds: Set<Uuid>) : FilesyncTrashAction
    data object EmptyTrash : FilesyncTrashAction
    data object DismissKeptFolders : FilesyncTrashAction
}

class FilesyncTrashViewModel(
    private val repository: FilesyncRepository,
    private val editor: FilesyncEditor,
) : ViewModel() {

    private val _uiState = MutableStateFlow(FilesyncTrashUiState())
    val uiState: StateFlow<FilesyncTrashUiState> = _uiState.asStateFlow()

    private val _events = Channel<FilesyncUiEvent>(Channel.BUFFERED)
    val events: Flow<FilesyncUiEvent> = _events.receiveAsFlow()

    /** What the list shows: Empty and Delete forever touch only these, as they were when listed. */
    private var shown = FilesyncTrash(FilesyncNodes(emptyMap(), emptyMap()))
    private var loadJob: Job? = null

    init {
        load()
        viewModelScope.launch { editor.changed.collect { load() } }
    }

    fun onAction(action: FilesyncTrashAction) {
        when (action) {
            FilesyncTrashAction.Refresh -> load()
            is FilesyncTrashAction.ToggleSelected -> _uiState.update {
                it.copy(selection = it.selection.select(action.nodeId, FilesyncSelectMode.Toggle, it.items.map { item -> item.node.nodeId }))
            }
            FilesyncTrashAction.ClearSelection -> _uiState.update { it.copy(selection = FilesyncSelection()) }
            is FilesyncTrashAction.Restore -> write(FilesyncNotice.Restored, FilesyncError.RestoreFailed) {
                editor.restore(action.nodeIds)
            }
            is FilesyncTrashAction.DeleteForever -> deleteForGood(action.nodeIds)
            FilesyncTrashAction.EmptyTrash -> deleteForGood(shown.itemOf.values.toSet())
            FilesyncTrashAction.DismissKeptFolders -> _uiState.update { it.copy(keptFolders = null) }
        }
    }

    private fun write(done: FilesyncNotice, failed: FilesyncError, deleting: Boolean = false, block: suspend () -> FilesyncWriteResult) {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(selection = FilesyncSelection()) }
        viewModelScope.launchBusy({ on -> _uiState.update { it.copy(busy = on, deleting = FilesyncProgress(0, 0).takeIf { on && deleting }) } }) { reportWrite(FilesyncUiEvent.Notice(done), failed, _events::send, block) }
    }

    private fun deleteForGood(items: Set<Uuid>) = write(FilesyncNotice.DeletedForever, FilesyncError.DeleteFailed, deleting = true) {
        editor.deleteForGood(items, shown.all.handles, ::showDeleting).also { result ->
            if (result.kept.isNotEmpty()) _uiState.update { it.copy(keptFolders = result.kept.map { folder -> FilesyncKeptInTrash(folder, shown.itemHolding(folder, items)) }) }
        }
    }

    private fun showDeleting(progress: FilesyncProgress) = _uiState.update { it.copy(deleting = progress) }

    private fun load() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, loadFailed = false) }
            try {
                val trash = FilesyncTrash(repository.listDeleted())
                val items = trash.items()
                val names = repository.folderNames(items.map { it.node.parentId }.toSet(), trash.all.nodes)
                val emptying = trash.emptying()
                shown = trash
                _uiState.update { state ->
                    state.copy(
                        isLoading = false,
                        items = items,
                        emptying = emptying,
                        folderNames = names,
                        selection = state.selection.keptIn(items.map { it.node.nodeId }),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(e, TAG) { "listing the trash failed" }
                _uiState.update { it.copy(isLoading = false, loadFailed = true) }
            }
        }
    }

    private companion object {
        const val TAG = "FilesyncTrashViewModel"
    }
}
