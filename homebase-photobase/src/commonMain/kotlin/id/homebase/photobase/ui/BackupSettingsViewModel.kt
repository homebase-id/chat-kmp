package id.homebase.photobase.ui

import id.homebase.api.image.MediaQuality
import id.homebase.api.image.SendQuality
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.photobase.backup.BackupSettings
import id.homebase.photobase.backup.BackupStatus
import id.homebase.photobase.backup.BatteryGuidance
import id.homebase.photobase.backup.DeviceAlbum
import id.homebase.photobase.backup.LibraryAccess
import id.homebase.photobase.backup.PhotoBackupController
import id.homebase.photobase.backup.addBackupAlbum
import id.homebase.photobase.backup.albumsLeftOut
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Clock

data class BackupSettingsUiState(
    val settings: BackupSettings = BackupSettings(),
    val status: BackupStatus = BackupStatus(),
    val albums: List<DeviceAlbum> = emptyList(),
    val cameraCoversAllAlbums: Boolean = false,
    val batteryGuidance: BatteryGuidance? = null,
    val confirmQuality: SendQuality? = null,
    val locationRequestOpen: Boolean = false,
) {
    val albumsLeftOut: List<DeviceAlbum> get() = albumsLeftOut(settings.albumIds, albums, cameraCoversAllAlbums)
}

sealed interface BackupSettingsUiAction {
    data class SetEnabled(val enabled: Boolean) : BackupSettingsUiAction
    data class SetWifiOnly(val wifiOnly: Boolean) : BackupSettingsUiAction
    data class SetVideosOnCellular(val allowed: Boolean) : BackupSettingsUiAction
    data class SetChargingOnly(val chargingOnly: Boolean) : BackupSettingsUiAction
    data class SetKeepPhoneCool(val keepPhoneCool: Boolean) : BackupSettingsUiAction
    data class SetIncludeLocations(val include: Boolean) : BackupSettingsUiAction
    data class SetNewestFirst(val newestFirst: Boolean) : BackupSettingsUiAction
    data class SetOnlyNewFromNow(val onlyNew: Boolean) : BackupSettingsUiAction
    data class SetAlbums(val albumIds: Set<String>) : BackupSettingsUiAction
    data class AddAlbum(val albumId: String) : BackupSettingsUiAction
    data class SetPhotoQuality(val quality: MediaQuality) : BackupSettingsUiAction
    data class SetVideoQuality(val quality: MediaQuality) : BackupSettingsUiAction
    data class ConfirmQuality(val photo: MediaQuality, val video: MediaQuality) : BackupSettingsUiAction
    data class ChooseQuality(val quality: SendQuality) : BackupSettingsUiAction
    data object CancelQuality : BackupSettingsUiAction
    data object LoadAlbums : BackupSettingsUiAction
    data object BackUpNow : BackupSettingsUiAction
    data object RecheckDriveAndBackUp : BackupSettingsUiAction
    data object RetryFailures : BackupSettingsUiAction
    data object PermissionChanged : BackupSettingsUiAction
    data object IncludeLocations : BackupSettingsUiAction
    data object Resumed : BackupSettingsUiAction
    data class LocationAnswered(val granted: Boolean) : BackupSettingsUiAction
}

class BackupSettingsViewModel(
    private val controller: PhotoBackupController,
    private val clock: Clock = Clock.System,
) : ViewModel() {
    private val _uiState = MutableStateFlow(
        BackupSettingsUiState(batteryGuidance = controller.batteryGuidance(), cameraCoversAllAlbums = controller.cameraCoversAllAlbums()),
    )
    val uiState: StateFlow<BackupSettingsUiState> = _uiState.asStateFlow()

    private var albumsLoad: Job? = null

    private val _photoLocationRequests = Channel<Boolean>(Channel.CONFLATED)
    val photoLocationRequests: Flow<Boolean> = _photoLocationRequests.receiveAsFlow()

    private val _photoLocationsIncluded = Channel<Unit>(Channel.CONFLATED)
    val photoLocationsIncluded: Flow<Unit> = _photoLocationsIncluded.receiveAsFlow()

    init {
        viewModelScope.launch {
            controller.settings.collect { settings -> _uiState.update { it.copy(settings = settings) } }
        }
        controller.status?.let { status ->
            viewModelScope.launch {
                status.collect { value ->
                    val ends = value.isLocationGrant() || value.libraryAccess == LibraryAccess.None
                    val before = _uiState.getAndUpdate { it.copy(status = value, locationRequestOpen = it.locationRequestOpen && !ends) }
                    if (before.locationRequestOpen && value.isLocationGrant()) _photoLocationsIncluded.trySend(Unit)
                }
            }
        }
        controller.refreshStatus()
    }

    fun onAction(action: BackupSettingsUiAction) {
        when (action) {
            is BackupSettingsUiAction.SetEnabled -> {
                val settings = controller.settings.value
                when {
                    !action.enabled -> {
                        closeLocationRequest()
                        controller.update(reason = "the backup switch") { it.copy(enabled = false) }
                    }
                    else -> _uiState.update { it.copy(confirmQuality = SendQuality(settings.photoQuality, settings.videoQuality)) }
                }
            }
            // One write: a run must never start with the qualities from before.
            is BackupSettingsUiAction.ConfirmQuality -> if (_uiState.value.confirmQuality != null) {
                _uiState.update { it.copy(confirmQuality = null) }
                turnOn { it.copy(photoQuality = action.photo, videoQuality = action.video, enabled = true) }
            }
            is BackupSettingsUiAction.ChooseQuality -> _uiState.update { state ->
                state.copy(confirmQuality = state.confirmQuality?.let { action.quality })
            }
            BackupSettingsUiAction.CancelQuality -> _uiState.update { it.copy(confirmQuality = null) }
            is BackupSettingsUiAction.SetWifiOnly -> controller.update { it.copy(wifiOnly = action.wifiOnly) }
            is BackupSettingsUiAction.SetVideosOnCellular -> controller.update { it.copy(videosOnCellular = action.allowed) }
            is BackupSettingsUiAction.SetChargingOnly -> controller.update { it.copy(chargingOnly = action.chargingOnly) }
            is BackupSettingsUiAction.SetKeepPhoneCool -> controller.update { it.copy(keepPhoneCool = action.keepPhoneCool) }
            is BackupSettingsUiAction.SetIncludeLocations -> controller.update { it.copy(includeLocations = action.include) }
            is BackupSettingsUiAction.SetNewestFirst -> controller.update { it.copy(newestFirst = action.newestFirst) }
            is BackupSettingsUiAction.SetOnlyNewFromNow -> controller.update {
                it.copy(onlyNewFromMs = if (action.onlyNew) clock.now().toEpochMilliseconds() else null)
            }
            is BackupSettingsUiAction.SetAlbums -> controller.update { it.copy(albumIds = action.albumIds) }
            is BackupSettingsUiAction.AddAlbum -> controller.update { it.copy(albumIds = addBackupAlbum(it.albumIds, action.albumId)) }
            is BackupSettingsUiAction.SetPhotoQuality -> controller.update { it.copy(photoQuality = action.quality) }
            is BackupSettingsUiAction.SetVideoQuality -> controller.update { it.copy(videoQuality = action.quality) }
            BackupSettingsUiAction.LoadAlbums -> {
                albumsLoad?.cancel()
                albumsLoad = viewModelScope.launch {
                    val albums = controller.albums()
                    _uiState.update { it.copy(albums = albums) }
                }
            }
            BackupSettingsUiAction.BackUpNow -> controller.backUpNow()
            BackupSettingsUiAction.RecheckDriveAndBackUp -> controller.recheckDriveAndBackUp()
            BackupSettingsUiAction.RetryFailures -> controller.retryFailures()
            BackupSettingsUiAction.PermissionChanged -> controller.onPermissionChanged()
            is BackupSettingsUiAction.LocationAnswered -> {
                if (!action.granted) closeLocationRequest()
                controller.onPermissionChanged()
            }
            // Back from system settings without a grant: no answer came, so the request ends here.
            BackupSettingsUiAction.Resumed -> if (_uiState.value.locationRequestOpen) {
                controller.refreshStatus { fresh -> if (fresh?.isLocationGrant() != true) closeLocationRequest() }
            }
            BackupSettingsUiAction.IncludeLocations -> {
                val before = _uiState.getAndUpdate { it.copy(locationRequestOpen = true) }
                if (!before.locationRequestOpen) _photoLocationRequests.trySend(true)
            }
        }
    }

    private fun turnOn(transform: (BackupSettings) -> BackupSettings) {
        controller.update(reason = "the backup switch", transform = transform)
        closeLocationRequest()
        if (_uiState.value.status.photoLocationsWithheld) _photoLocationRequests.trySend(false)
    }

    private fun closeLocationRequest() = _uiState.update { it.copy(locationRequestOpen = false) }

    // Losing library access also clears the withheld flag, and that isn't a grant.
    private fun BackupStatus.isLocationGrant() = !photoLocationsWithheld && libraryAccess != LibraryAccess.None
}
