package id.homebase.core.ui.screens.syncprompt

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.SyncPrompt
import id.homebase.api.sync.syncPrompt
import id.homebase.api.youauth.AppDrives
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.session.IdentityScoped
import id.homebase.core.ui.screens.privatedrive.SignInAgainAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

data class DriveSyncPromptUiState(val prompt: SyncPrompt? = null, val signInFailed: Boolean = false)

/** One prompt, whichever of the own drives failed, or whichever app with a drive turned on has no sign-in. */
class DriveSyncPromptViewModel(
    private val driveSyncManager: DriveSyncManager,
    optIn: PrivateDriveOptIn,
    private val appDrives: AppDrives,
) : ViewModel(), IdentityScoped {
    private val _uiState = MutableStateFlow(
        // The apps' sign-ins are read once loaded, below: a start with a locked keychain hasn't read them yet.
        DriveSyncPromptUiState(prompt = syncPrompt(driveSyncManager.driveStatuses.value)),
    )
    val uiState: StateFlow<DriveSyncPromptUiState> = _uiState.asStateFlow()

    private val signIn = SignInAgainAction(optIn, viewModelScope) { failed -> _uiState.update { it.copy(signInFailed = failed) } }
    val openSignIn: Flow<String> = signIn.open

    init {
        viewModelScope.launch {
            // Not awaited: the own drives' prompt goes on meanwhile, and an app counts only once its sign-in is read.
            launch { appDrives.load() }
            val perApp = appDrives.apps.map { (app, drives) ->
                val session = app.session
                combine(session.loaded, session.signIn, session.notInstalled) { loaded, token, notInstalled ->
                    if (loaded && token == null && !notInstalled) drives.mapTo(HashSet<Uuid>()) { it.alias } else emptySet<Uuid>()
                }
            }
            val signedOut = if (perApp.isEmpty()) flowOf(emptySet<Uuid>()) else combine(perApp) { sets -> sets.flatMapTo(HashSet<Uuid>()) { it } }
            combine(driveSyncManager.driveStatuses, signedOut, ::Pair).collect { (statuses, signedOutDrives) ->
                _uiState.update {
                    val prompt = syncPrompt(statuses, it.prompt, signedOutDrives)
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
