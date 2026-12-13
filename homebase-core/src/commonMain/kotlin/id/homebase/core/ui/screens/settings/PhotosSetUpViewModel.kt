package id.homebase.core.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.youauth.AppSession
import id.homebase.core.config.PHOTOS_MINI_APP
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.ui.screens.privatedrive.AppSetUp

class PhotosSetUpViewModel(session: AppSession, optIn: PrivateDriveOptIn) : ViewModel() {
    val setUp = AppSetUp(PHOTOS_MINI_APP, session, optIn, viewModelScope)
}
