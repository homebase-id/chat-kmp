package id.homebase.core.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.youauth.AppClient
import id.homebase.core.ui.screens.privatedrive.AppSetUp
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class PhotosSetUpViewModel(photos: AppClient, val setUp: AppSetUp) : ViewModel() {
    val keyMissing = photos.driveKeys.lockedDrives.map { it.isNotEmpty() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
}
