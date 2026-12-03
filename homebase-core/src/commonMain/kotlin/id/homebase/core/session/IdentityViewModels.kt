package id.homebase.core.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

/**
 * Held in the window's store, so it goes with the window; clears at sign-out and on an identity switch.
 * The session closes off the main thread, so the clear is collected on viewModelScope's main dispatcher.
 */
internal class IdentityViewModelStores(session: IdentitySessionScope) : ViewModel() {
    private var store: ViewModelStore? = null

    // Snapshot state, not a flow: composition must stop seeing a store in the same step that clears it.
    var owner by mutableStateOf<ViewModelStoreOwner?>(null)
        private set

    init {
        viewModelScope.launch {
            session.currentScope.collect { scope ->
                store?.clear()
                store = scope?.let { ViewModelStore() }
                owner = store?.let { IdentityViewModelStoreOwner(it) }
            }
        }
    }

    override fun onCleared() {
        store?.clear()
    }
}

private class IdentityViewModelStoreOwner(override val viewModelStore: ViewModelStore) : ViewModelStoreOwner

/** The signed-in identity's store in this window, or null while signed out. */
@Composable
fun rememberIdentityViewModelStoreOwner(): ViewModelStoreOwner? {
    val session = koinInject<IdentitySessionScope>()
    return viewModel { IdentityViewModelStores(session) }.owner
}

@Composable
inline fun <reified T : ViewModel> ViewModelStoreOwner?.identityViewModel(): T? =
    this?.let { koinViewModel<T>(viewModelStoreOwner = it) }
