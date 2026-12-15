package id.homebase.core.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.youauth.AppClient
import id.homebase.core.config.PHOTOS_MINI_APP
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.ui.screens.privatedrive.AppSetUp
import id.homebase.photobase.ui.PhotosSignIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class PhotosSetUpViewModel(photos: AppClient, optIn: PrivateDriveOptIn) : ViewModel() {
    val setUp = AppSetUp(PHOTOS_MINI_APP, photos.session, optIn, viewModelScope)

    val keyMissing = photos.driveKeys.lockedDrives.map { it.isNotEmpty() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val signIn = object : PhotosSignIn {
        override val needsSetUp = setUp.needsSetUp
        override val signedIn = setUp.signedIn
        override fun press(action: suspend () -> Unit) = setUp.press(action)
        override fun withdraw() = setUp.withdraw()
    }
}
