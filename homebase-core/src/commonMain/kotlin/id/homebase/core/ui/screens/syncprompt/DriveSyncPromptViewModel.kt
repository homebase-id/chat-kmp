package id.homebase.core.ui.screens.syncprompt

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.SyncPrompt
import id.homebase.api.sync.syncPrompt
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.session.IdentityScoped
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DriveSyncPromptUiState(val prompt: SyncPrompt? = null, val signInFailed: Boolean = false)

/** The one prompt for the own drives' sync failures the user can fix, whichever drives failed. */
class DriveSyncPromptViewModel(
    private val driveSyncManager: DriveSyncManager,
    private val optIn: PrivateDriveOptIn,
) : ViewModel(), IdentityScoped {
    private val _uiState = MutableStateFlow(DriveSyncPromptUiState(prompt = syncPrompt(driveSyncManager.driveStatuses.value)))
    val uiState: StateFlow<DriveSyncPromptUiState> = _uiState.asStateFlow()

    // Opened by the composition showing now, not one from before a rotation; kept until one collects it.
    private val _openSignIn = Channel<String>(Channel.CONFLATED)
    val openSignIn: Flow<String> = _openSignIn.receiveAsFlow()

    init {
        viewModelScope.launch {
            driveSyncManager.driveStatuses.map(::syncPrompt).distinctUntilChanged().collect { prompt ->
                _uiState.update { it.copy(prompt = prompt) }
            }
        }
    }

    /** The new token, or the drive key it brings, reconnects and syncs every drive again. */
    fun signInAgain() {
        _uiState.update { it.copy(signInFailed = false) }
        viewModelScope.launch { optIn.signInAgain(open = { _openSignIn.send(it) }, failed = { _uiState.update { it.copy(signInFailed = true) } }) }
    }

    /** Nothing else retries a failed local write: it doesn't clear up by itself. */
    fun tryAgain() {
        viewModelScope.launch { driveSyncManager.syncAll() }
    }
}
