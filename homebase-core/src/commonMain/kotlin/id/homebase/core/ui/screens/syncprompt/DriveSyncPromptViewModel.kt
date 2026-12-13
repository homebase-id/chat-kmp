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
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.combine
import id.homebase.api.sync.DriveStatus
import id.homebase.api.youauth.AppDrives

data class DriveSyncPromptUiState(val prompt: SyncPrompt? = null, val signInFailed: Boolean = false)

/** One prompt, whichever of the own drives failed, or whichever app with a drive turned on has no sign-in. */
class DriveSyncPromptViewModel(
    private val driveSyncManager: DriveSyncManager,
    optIn: PrivateDriveOptIn,
    private val appDrives: AppDrives,
) : ViewModel(), IdentityScoped {
    private val _uiState = MutableStateFlow(DriveSyncPromptUiState(prompt = prompt(driveSyncManager.driveStatuses.value)))
    val uiState: StateFlow<DriveSyncPromptUiState> = _uiState.asStateFlow()

    private val signIn = SignInAgainAction(optIn, viewModelScope) { failed -> _uiState.update { it.copy(signInFailed = failed) } }
    val openSignIn: Flow<String> = signIn.open

    init {
        viewModelScope.launch {
            val signIns = appDrives.apps.keys.map { it.session.signIn }
            val anySignInChange = if (signIns.isEmpty()) flowOf(Unit) else combine(signIns) { }
            combine(driveSyncManager.driveStatuses, anySignInChange) { statuses, _ -> statuses }.collect { statuses ->
                _uiState.update {
                    val prompt = prompt(statuses, it.prompt)
                    // An earlier sign-in that couldn't start says nothing about a later prompt.
                    it.copy(prompt = prompt, signInFailed = it.signInFailed && prompt == it.prompt)
                }
            }
        }
    }

    private fun prompt(statuses: Map<Uuid, DriveStatus>, previous: SyncPrompt? = null): SyncPrompt? {
        val signedOut = appDrives.apps.filterKeys { it.session.signIn.value == null }.values.flatten().mapTo(HashSet()) { it.alias }
        return syncPromptWithApps(statuses, signedOut, previous)
    }

    /** The new token, or the drive key it brings, reconnects and syncs every drive again. */
    fun signInAgain() = signIn.start()

    /** A failed local write doesn't clear up by itself: only this or the next reconnect tries it again. */
    fun tryAgain() {
        viewModelScope.launch { driveSyncManager.syncAll() }
    }
}

// One sign-in again brings every app's token, so an app with a drive turned on and no sign-in asks as the whole app does.
internal fun syncPromptWithApps(statuses: Map<Uuid, DriveStatus>, signedOutAppDrives: Set<Uuid>, previous: SyncPrompt? = null): SyncPrompt? =
    if (signedOutAppDrives.any { it in statuses }) SyncPrompt.SignInAgain else syncPrompt(statuses, previous)
