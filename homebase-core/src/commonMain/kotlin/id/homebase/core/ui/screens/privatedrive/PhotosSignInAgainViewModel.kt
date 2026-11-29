package id.homebase.core.ui.screens.privatedrive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.core.privatedrive.PhotosPrivateDrive
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.session.IdentityScoped
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PhotosSignInAgainUiState(val needsSignIn: Boolean = false, val failed: Boolean = false)

/** The Photos status screen's sign-in again: whether it is due, and starting it. */
class PhotosSignInAgainViewModel(private val optIn: PrivateDriveOptIn) : ViewModel(), IdentityScoped {
    private val _uiState = MutableStateFlow(PhotosSignInAgainUiState(needsSignIn = optIn.currentState(PhotosPrivateDrive).needsSignIn))
    val uiState: StateFlow<PhotosSignInAgainUiState> = _uiState.asStateFlow()

    private val signIn = SignInAgainAction(optIn, viewModelScope) { failed -> _uiState.update { it.copy(failed = failed) } }
    val openSignIn: Flow<String> = signIn.open

    init {
        viewModelScope.launch { optIn.state(PhotosPrivateDrive).collect { state -> _uiState.update { it.copy(needsSignIn = state.needsSignIn) } } }
    }

    fun signInAgain() = signIn.start()
}
