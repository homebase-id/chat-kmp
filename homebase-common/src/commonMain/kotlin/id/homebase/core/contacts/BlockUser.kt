package id.homebase.core.contacts

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import co.touchlab.kermit.Logger
import id.homebase.api.common.OdinId
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.util.FailureReason
import id.homebase.core.util.failureReason
import id.homebase.core.util.text
import id.homebase.core.widget.BusyLabel
import id.homebase.resources.MR
import id.homebase.resources.block_user_blocking
import id.homebase.resources.block_user_done
import id.homebase.resources.block_user_failed
import id.homebase.resources.cancel
import id.homebase.resources.chat_message_block
import id.homebase.resources.chat_message_block_confirm_body
import id.homebase.resources.chat_message_block_confirm_title
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

data class BlockUserUiState(val asking: OdinId? = null, val busy: Boolean = false)

sealed interface BlockUserEvent {
    data class Blocked(val odinId: OdinId) : BlockUserEvent
    data class Failed(val reason: FailureReason) : BlockUserEvent
}

class BlockUserViewModel(private val connectionService: ConnectionService) : ViewModel() {
    private val _uiState = MutableStateFlow(BlockUserUiState())
    val uiState: StateFlow<BlockUserUiState> = _uiState.asStateFlow()

    // Kept until shown: the screen can be rebuilt while a block runs.
    private val _events = Channel<BlockUserEvent>(Channel.BUFFERED)
    val events: Flow<BlockUserEvent> = _events.receiveAsFlow()

    fun ask(odinId: OdinId) = _uiState.update { if (it.busy) it else BlockUserUiState(asking = odinId) }

    fun cancel() = _uiState.update { if (it.busy) it else BlockUserUiState() }

    fun confirm() {
        val (odinId, busy) = _uiState.value
        if (odinId == null || busy) return
        _uiState.update { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                connectionService.block(odinId)
                _events.trySend(BlockUserEvent.Blocked(odinId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e, "BlockUserViewModel") { "Blocking $odinId failed" }
                _events.trySend(BlockUserEvent.Failed(e.failureReason()))
            } finally {
                _uiState.value = BlockUserUiState()
            }
        }
    }
}

/** Asks before blocking someone, blocks them, and says in [snackbarHostState] how it went. */
@Composable
fun rememberBlockUser(snackbarHostState: SnackbarHostState): (OdinId) -> Unit {
    val connectionService = koinInject<ConnectionService>()
    // A post and its comments share a view model store, and each needs its own.
    val key = rememberSaveable { Uuid.random().toString() }
    val viewModel = viewModel(key = key) { BlockUserViewModel(connectionService) }
    LaunchedEffect(viewModel, snackbarHostState) {
        viewModel.events.collect { event ->
            val message = when (event) {
                is BlockUserEvent.Blocked -> TranslationUtil.getString(MR.string.block_user_done, event.odinId.domainName)
                is BlockUserEvent.Failed -> TranslationUtil.getString(MR.string.block_user_failed, event.reason.text())
            }
            launch { snackbarHostState.showSnackbar(message) }
        }
    }
    BlockUserDialog(viewModel)
    return viewModel::ask
}

@Composable
private fun BlockUserDialog(viewModel: BlockUserViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    if (uiState.asking == null) return
    AlertDialog(
        onDismissRequest = viewModel::cancel,
        title = { Text(stringResource(MR.string.chat_message_block_confirm_title)) },
        text = { Text(stringResource(MR.string.chat_message_block_confirm_body)) },
        confirmButton = {
            TextButton(onClick = viewModel::confirm, enabled = !uiState.busy) {
                BusyLabel(uiState.busy, idle = MR.string.chat_message_block, working = MR.string.block_user_blocking)
            }
        },
        dismissButton = {
            TextButton(onClick = viewModel::cancel, enabled = !uiState.busy) { Text(stringResource(MR.string.cancel)) }
        },
    )
}
