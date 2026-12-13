package id.homebase.photobase.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.image.MediaQuality
import id.homebase.api.image.SendQuality
import id.homebase.chat.conversationlist.ExtendPermissionUiState
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.photobase.backup.BackupSettings
import id.homebase.photobase.backup.PhotoBackupController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PhotobaseSetupStep { Checking, Onboarding, Finishing, ConfirmQuality, Installed }

/** [installed]: null until the server has answered. */
data class PhotobaseSetupUiState(
    val installed: Boolean? = null,
    val setupInitiated: Boolean = false,
    val checkFailed: Boolean = false,
    /** Away in the owner console, or back and waiting on the recheck: the last verdict is stale. */
    val finishing: Boolean = false,
    val qualityUnconfirmed: Boolean = false,
    val quality: SendQuality = BackupSettings().let { SendQuality(it.photoQuality, it.videoQuality) },
) {
    val step: PhotobaseSetupStep
        get() = when (installed) {
            null -> PhotobaseSetupStep.Checking
            false -> if (finishing) PhotobaseSetupStep.Finishing else PhotobaseSetupStep.Onboarding
            true -> if (qualityUnconfirmed) PhotobaseSetupStep.ConfirmQuality else PhotobaseSetupStep.Installed
        }
}

sealed interface PhotobaseSetupUiAction {
    data object SetupClicked : PhotobaseSetupUiAction
    data object Paused : PhotobaseSetupUiAction
    data object Resumed : PhotobaseSetupUiAction
    data object SetupLeft : PhotobaseSetupUiAction
    data object RetryCheck : PhotobaseSetupUiAction
    data object OpenedOwnerConsole : PhotobaseSetupUiAction
    data object FinishingCancelled : PhotobaseSetupUiAction
    data class SetPhotoQuality(val quality: MediaQuality) : PhotobaseSetupUiAction
    data class SetVideoQuality(val quality: MediaQuality) : PhotobaseSetupUiAction
    data object QualityConfirmed : PhotobaseSetupUiAction
    data object LibraryAccessChanged : PhotobaseSetupUiAction
    data object Dismissed : PhotobaseSetupUiAction
}

/** Photos' own sign-in, as its setup uses it: whether it needs a Set up, running one before [press]'s action, and taking one back. */
interface PhotosSignIn {
    val needsSetUp: StateFlow<Boolean>
    /** False also while a locked start hasn't read the stored one yet. */
    val signedIn: StateFlow<Boolean>
    fun press(action: suspend () -> Unit)
    fun withdraw()
}

/**
 * Installing Photobase is what creates the Photos drive; Photos' Set up does it, in a browser.
 * [onInstalled] mounts the drive, so the drive sync keeps the gallery's copy of it current.
 * [backup] is null where this device can't back up, and then there are no qualities to confirm.
 * [signIn] is Photos' own, which its grant is checked on.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PhotobaseSetupViewModel(
    val extendPermissionViewModel: ExtendPermissionViewModel,
    private val onNotInstalled: () -> Unit = {},
    private val onInstalled: suspend () -> Unit = {},
    private val backup: PhotoBackupController? = null,
    private val signIn: PhotosSignIn? = null,
) : ViewModel() {
    private val needsSetUp = signIn?.needsSetUp ?: MutableStateFlow(false)
    private val signedIn = signIn?.signedIn ?: MutableStateFlow(true)

    private val _uiState = MutableStateFlow(PhotobaseSetupUiState())
    val uiState: StateFlow<PhotobaseSetupUiState> = _uiState.asStateFlow()

    private val _libraryAccessRequests = Channel<Unit>(Channel.CONFLATED)
    val libraryAccessRequests: Flow<Unit> = _libraryAccessRequests.receiveAsFlow()

    private var setupPaused = false
    // Set from Continue until its write lands: a write queued before it can't bring the screen back.
    private var confirmSent = false

    init {
        addCloseable(extendPermissionViewModel)
        viewModelScope.launch {
            // Without a sign-in its grant can't be checked: onboarding shows, and the server is asked nothing.
            combine(needsSetUp, signedIn, ::Pair).flatMapLatest { (needs, signedIn) ->
                if (needs) {
                    onNotInstalled()
                    extendPermissionViewModel.forgetVerdict()
                    setupPaused = false
                    // A device that never backed up asks for the qualities after its Set up, as a first install does.
                    backup?.takeIf { !it.settings.value.enabled && !it.settings.value.qualityUnconfirmed }?.update { it.copy(qualityUnconfirmed = true) }
                    _uiState.update { it.copy(installed = false, checkFailed = false, finishing = false, setupInitiated = false) }
                    emptyFlow()
                } else if (!signedIn) {
                    // The stored one is still being read: checking now would only fail.
                    emptyFlow()
                } else {
                    extendPermissionViewModel.recheckPermissions()
                    combine(extendPermissionViewModel.permissionsChecked, extendPermissionViewModel.permissionsGranted) { checked, granted ->
                        if (granted) true else if (checked) false else null
                    }
                }
            }
                .collect { installed ->
                    if (installed == true) {
                        signIn?.withdraw()
                        setupPaused = false
                        // Not inline, so the gallery doesn't wait on the mount.
                        viewModelScope.launch { onInstalled() }
                    }
                    if (installed == false) {
                        onNotInstalled()
                        backup?.let { controller ->
                            if (!controller.settings.value.qualityUnconfirmed) controller.update { it.copy(qualityUnconfirmed = true) }
                        }
                    }
                    _uiState.update {
                        it.copy(
                            installed = installed,
                            setupInitiated = if (installed == true) false else it.setupInitiated,
                            finishing = if (installed == true) false else it.finishing,
                        )
                    }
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
        viewModelScope.launch {
            extendPermissionViewModel.checkFailed.filter { !needsSetUp.value }.collect { failed ->
                _uiState.update { it.copy(checkFailed = failed, finishing = it.finishing && !failed) }
            }
        }
        viewModelScope.launch { extendPermissionViewModel.cancelled.collect { signIn?.withdraw() } }
        viewModelScope.launch {
            // Cancelled in the owner console while away: coming back must not ask again.
            extendPermissionViewModel.navigateAwayRequest.collect {
                setupPaused = false
                _uiState.update { it.copy(finishing = false) }
            }
        }
        viewModelScope.launch {
            extendPermissionViewModel.uiState
                .filter { it is ExtendPermissionUiState.Dismissed }
                .collect { _uiState.update { state -> state.copy(setupInitiated = false) } }
        }
        viewModelScope.launch {
            // Still missing after the return: back to onboarding, where the dialog asks again.
            extendPermissionViewModel.uiState
                .filter { it is ExtendPermissionUiState.ShowDialog }
                .collect { _uiState.update { state -> state.copy(finishing = false) } }
        }
    }

    fun onAction(action: PhotobaseSetupUiAction) {
        when (action) {
            // Photos' Set up first when it has no sign-in, whose sign-in presses again.
            PhotobaseSetupUiAction.SetupClicked -> signIn?.press(::checkForSetup) ?: checkForSetup()
            // Leaving Chat makes setup's verdict stale: recheck on return.
            PhotobaseSetupUiAction.Paused -> if (_uiState.value.setupInitiated) {
                setupPaused = true
                extendPermissionViewModel.dismissDialog()
            }
            PhotobaseSetupUiAction.Resumed -> if (setupPaused) {
                setupPaused = false
                onAction(PhotobaseSetupUiAction.SetupClicked)
            }
            PhotobaseSetupUiAction.SetupLeft -> {
                setupPaused = false
                _uiState.update { it.copy(finishing = false) }
            }
            // Marked at the click, not ON_PAUSE: the dialog's own dismiss can clear setupInitiated first.
            PhotobaseSetupUiAction.OpenedOwnerConsole -> {
                setupPaused = true
                _uiState.update { it.copy(finishing = true) }
            }
            // Drops the in-flight recheck too, so its dialog can't pop up over onboarding.
            PhotobaseSetupUiAction.FinishingCancelled -> {
                setupPaused = false
                extendPermissionViewModel.dismissDialog()
                _uiState.update { it.copy(finishing = false) }
            }
            PhotobaseSetupUiAction.RetryCheck -> extendPermissionViewModel.recheckPermissions()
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
            PhotobaseSetupUiAction.Dismissed -> signIn?.withdraw()
        }
    }

    private fun checkForSetup() {
        _uiState.update { it.copy(setupInitiated = true) }
        extendPermissionViewModel.recheckPermissions()
    }
}

private const val TAG = "PhotobaseSetup"
