package id.homebase.core.ui.screens.syncprompt

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.SyncPrompt
import id.homebase.api.sync.syncPrompt
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.session.IdentityScoped
import id.homebase.core.ui.screens.privatedrive.SignInAgainAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DriveSyncPromptUiState(val prompt: SyncPrompt? = null, val signInFailed: Boolean = false)

/** One prompt, whichever of the own drives failed. */
class DriveSyncPromptViewModel(
    private val driveSyncManager: DriveSyncManager,
    optIn: PrivateDriveOptIn,
) : ViewModel(), IdentityScoped {
    private val _uiState = MutableStateFlow(DriveSyncPromptUiState(prompt = syncPrompt(driveSyncManager.driveStatuses.value)))
    val uiState: StateFlow<DriveSyncPromptUiState> = _uiState.asStateFlow()

    private val signIn = SignInAgainAction(optIn, viewModelScope) { failed -> _uiState.update { it.copy(signInFailed = failed) } }
    val openSignIn: Flow<String> = signIn.open

    init {
        viewModelScope.launch {
            driveSyncManager.driveStatuses.collect { statuses ->
                _uiState.update {
                    val prompt = syncPrompt(statuses, it.prompt)
                    // An earlier sign-in that couldn't start says nothing about a later prompt.
                    it.copy(prompt = prompt, signInFailed = it.signInFailed && prompt == it.prompt)
                }
            }
        }
    }

    /** The new token, or the drive key it brings, reconnects and syncs every drive again. */
    fun signInAgain() = signIn.start()

    /** A failed local write doesn't clear up by itself: only this or the next reconnect tries it again. */
    fun tryAgain() {
        viewModelScope.launch { driveSyncManager.syncAll() }
    }
}
