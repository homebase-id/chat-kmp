package id.homebase.core.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.youauth.AppSession
import id.homebase.core.config.PHOTOS_MINI_APP
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.ui.screens.privatedrive.AppSetUp
import id.homebase.photobase.ui.PhotosSignIn

class PhotosSetUpViewModel(session: AppSession, optIn: PrivateDriveOptIn) : ViewModel() {
    val setUp = AppSetUp(PHOTOS_MINI_APP, session, optIn, viewModelScope)

    /** Photos' sign-in has no key to its private drive: backup waits for a sign-in again. */
    val keyMissing = session.keyMissing

    val signIn = object : PhotosSignIn {
        override val needsSetUp = setUp.needsSetUp
        override val signedIn = setUp.signedIn
        override fun press(action: suspend () -> Unit) = setUp.press(action)
        override fun withdraw() = setUp.withdraw()
    }
}
