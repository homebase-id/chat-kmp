package id.homebase.core.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

/**
 * Held in the window's store, so it goes with the window; clears at sign-out and on an identity switch.
 * The session closes off the main thread, so the clear is collected on viewModelScope's main dispatcher.
 */
internal class IdentityViewModelStores(session: IdentitySessionScope) : ViewModel() {
    private var store: ViewModelStore? = null
    private val _owner = MutableStateFlow<ViewModelStoreOwner?>(null)
    val owner: StateFlow<ViewModelStoreOwner?> = _owner.asStateFlow()

    init {
        viewModelScope.launch {
            session.currentScope.collect { scope ->
                store?.clear()
                store = scope?.let { ViewModelStore() }
                _owner.value = store?.let { IdentityViewModelStoreOwner(it) }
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
    val stores = viewModel { IdentityViewModelStores(session) }
    val owner by stores.owner.collectAsStateWithLifecycle()
    return owner
}

@Composable
inline fun <reified T : ViewModel> ViewModelStoreOwner?.identityViewModel(): T? =
    this?.let { koinViewModel<T>(viewModelStoreOwner = it) }
