package id.homebase.photobase.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.image.MediaQuality
import id.homebase.api.image.SendQuality
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.chat.miniapp.MiniAppGateState
import id.homebase.chat.miniapp.MiniAppStep
import id.homebase.photobase.backup.BackupSettings
import id.homebase.photobase.backup.PhotoBackupController
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
 * One Photos screen's set-up steps over Photos' one [gate]: installing Photobase is what creates the Photos drive;
 * Photos' Set up does it, in a browser. [backup] is null where this device can't back up, and then there are no
 * qualities to confirm.
 */
class PhotobaseSetupViewModel(
    val gate: MiniAppGate,
    private val backup: PhotoBackupController? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(PhotobaseSetupUiState())
    val uiState: StateFlow<PhotobaseSetupUiState> = _uiState.asStateFlow()

    private val _libraryAccessRequests = Channel<Unit>(Channel.CONFLATED)
    val libraryAccessRequests: Flow<Unit> = _libraryAccessRequests.receiveAsFlow()

    // Set from Continue until its write lands: a write queued before it can't bring the screen back.
    private var confirmSent = false

    init {
        viewModelScope.launch {
            gate.state.collect { gate ->
                // Ends once back from the owner console with a verdict: still missing, the dialog asks again over the content.
                _uiState.update { it.copy(gate = gate, finishing = it.finishing && gate.away && !gate.granted && !gate.checkFailed && gate.installed == true) }
            }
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
            // Marked at the click, not ON_PAUSE, after the gate marked the user away.
            PhotobaseSetupUiAction.OpenedOwnerConsole -> _uiState.update { it.copy(finishing = true) }
            // A no, as the dialog's Cancel is.
            PhotobaseSetupUiAction.FinishingCancelled -> {
                gate.decline()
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
