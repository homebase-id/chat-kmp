package id.homebase.photobase.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.image.MediaQuality
import id.homebase.api.image.SendQuality
import id.homebase.chat.conversationlist.ExtendPermissionUiState
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.chat.miniapp.MiniAppGateState
import id.homebase.api.client.drives.TargetDrive
import id.homebase.chat.miniapp.MiniAppSignIn
import id.homebase.chat.miniapp.MiniAppStep
import id.homebase.photobase.backup.BackupSettings
import id.homebase.photobase.backup.PhotoBackupController
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Photos' own steps over its gate's: a new install confirms its qualities once the whole grant is there. */
enum class PhotobaseSetupStep { Checking, SetUp, Finishing, ConfirmQuality, Installed }

data class PhotobaseSetupUiState(
    val gate: MiniAppGateState = MiniAppGateState(),
    /** Away in the owner console, or back and waiting on the recheck: the last verdict is stale. */
    val finishing: Boolean = false,
    val qualityUnconfirmed: Boolean = false,
    val quality: SendQuality = BackupSettings().let { SendQuality(it.photoQuality, it.videoQuality) },
) {
    val step: PhotobaseSetupStep
        get() = when (gate.step) {
            MiniAppStep.Checking -> PhotobaseSetupStep.Checking
            MiniAppStep.SetUp -> PhotobaseSetupStep.SetUp
            MiniAppStep.Installed -> when {
                !gate.granted -> if (finishing) PhotobaseSetupStep.Finishing else PhotobaseSetupStep.Installed
                qualityUnconfirmed -> PhotobaseSetupStep.ConfirmQuality
                else -> PhotobaseSetupStep.Installed
            }
        }
}

sealed interface PhotobaseSetupUiAction {
    data object OpenedOwnerConsole : PhotobaseSetupUiAction
    data object FinishingCancelled : PhotobaseSetupUiAction
    data object SetupLeft : PhotobaseSetupUiAction
    data class SetPhotoQuality(val quality: MediaQuality) : PhotobaseSetupUiAction
    data class SetVideoQuality(val quality: MediaQuality) : PhotobaseSetupUiAction
    data object QualityConfirmed : PhotobaseSetupUiAction
    data object LibraryAccessChanged : PhotobaseSetupUiAction
}

/**
 * Installing Photobase is what creates the Photos drive; Photos' Set up does it, in a browser.
 * [onInstalled] mounts the drive, so the drive sync keeps the gallery's copy of it current.
 * [backup] is null where this device can't back up, and then there are no qualities to confirm.
 * [signIn] is Photos' own, which its grant is checked on.
 */
class PhotobaseSetupViewModel(
    extendPermissionViewModel: ExtendPermissionViewModel,
    signIn: MiniAppSignIn,
    ownDrive: TargetDrive? = null,
    onNotInstalled: () -> Unit = {},
    onInstalled: suspend () -> Unit = {},
    private val backup: PhotoBackupController? = null,
) : ViewModel() {
    val gate = MiniAppGate(extendPermissionViewModel, signIn, viewModelScope, ownDrive, onNotInstalled, onInstalled)

    private val _uiState = MutableStateFlow(PhotobaseSetupUiState())
    val uiState: StateFlow<PhotobaseSetupUiState> = _uiState.asStateFlow()

    private val _libraryAccessRequests = Channel<Unit>(Channel.CONFLATED)
    val libraryAccessRequests: Flow<Unit> = _libraryAccessRequests.receiveAsFlow()

    // Set from Continue until its write lands: a write queued before it can't bring the screen back.
    private var confirmSent = false

    init {
        addCloseable(extendPermissionViewModel)
        viewModelScope.launch {
            gate.state.collect { gate ->
                _uiState.update { it.copy(gate = gate, finishing = it.finishing && !gate.granted && !gate.checkFailed && gate.installed == true) }
            }
        }
        // Cancelled in the owner console, or still missing after the return: the dialog asks again, over the content.
        viewModelScope.launch { extendPermissionViewModel.navigateAwayRequest.collect { _uiState.update { it.copy(finishing = false) } } }
        viewModelScope.launch {
            extendPermissionViewModel.uiState.filter { it is ExtendPermissionUiState.ShowDialog }.collect { _uiState.update { it.copy(finishing = false) } }
        }
        backup?.let { controller ->
            viewModelScope.launch {
                controller.settings.collect { settings ->
                    _uiState.update {
                        it.copy(
                            qualityUnconfirmed = settings.qualityUnconfirmed && !confirmSent,
                            quality = SendQuality(settings.photoQuality, settings.videoQuality),
                        )
                    }
                }
            }
        }
    }

    fun onAction(action: PhotobaseSetupUiAction) {
        when (action) {
            // Marked at the click, not ON_PAUSE: the dialog's own dismiss comes first.
            PhotobaseSetupUiAction.OpenedOwnerConsole -> _uiState.update { it.copy(finishing = true) }
            // A no, as the dialog's Cancel is: the recheck still out can't bring the dialog back.
            PhotobaseSetupUiAction.FinishingCancelled -> {
                gate.permissions.cancelDialog()
                _uiState.update { it.copy(finishing = false) }
            }
            PhotobaseSetupUiAction.SetupLeft -> _uiState.update { it.copy(finishing = false) }
            is PhotobaseSetupUiAction.SetPhotoQuality -> backup?.update { it.copy(photoQuality = action.quality) }
            is PhotobaseSetupUiAction.SetVideoQuality -> backup?.update { it.copy(videoQuality = action.quality) }
            // This screen only follows a fresh Photobase install, and installing it means wanting backup.
            PhotobaseSetupUiAction.QualityConfirmed -> backup?.takeIf { !confirmSent && _uiState.value.qualityUnconfirmed }?.let { controller ->
                confirmSent = true
                _uiState.update { it.copy(qualityUnconfirmed = false) }
                val before = controller.settings.value
                val turnsOn = !before.enabled
                Logger.i(tag = TAG) {
                    "install quality confirmed: turning backup on=$turnsOn (was enabled=${before.enabled}, isSurelyOff=${controller.isSurelyOff})"
                }
                val write = controller.update(reason = "install Continue") {
                    it.copy(qualityUnconfirmed = false, enabled = true)
                }
                viewModelScope.launch {
                    write.join()
                    confirmSent = false
                    _uiState.update { it.copy(qualityUnconfirmed = controller.settings.value.qualityUnconfirmed) }
                    if (turnsOn && controller.settings.value.enabled) _libraryAccessRequests.trySend(Unit)
                }
            }
            PhotobaseSetupUiAction.LibraryAccessChanged -> backup?.onPermissionChanged()
        }
    }
}

private const val TAG = "PhotobaseSetup"
