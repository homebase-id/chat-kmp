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
import org.koin.core.scope.Scope

/**
 * Held in the window's store, so it goes with the window; clears at sign-out and on an identity switch.
 * The session closes off the main thread, so the clear is collected on viewModelScope's main dispatcher.
 */
internal class IdentityViewModelStores(session: IdentitySessionScope) : ViewModel() {
    // Snapshot state, not a flow: composition must stop seeing a store in the same step that clears it.
    var owner by mutableStateOf<IdentityViewModelStoreOwner?>(null)
        private set

    init {
        viewModelScope.launch {
            session.currentScope.collect { scope ->
                val old = owner
                owner = scope?.let { IdentityViewModelStoreOwner(it, ViewModelStore()) }
                old?.viewModelStore?.clear()
            }
        }
    }

    override fun onCleared() {
        owner?.viewModelStore?.clear()
    }
}

internal class IdentityViewModelStoreOwner(val scope: Scope, override val viewModelStore: ViewModelStore) : ViewModelStoreOwner

/**
 * [session]'s store in this window, or null while signed out. Its collectors and this one's can be a frame
 * apart, so a store made for another session is never returned.
 */
@Composable
fun rememberIdentityViewModelStoreOwner(session: Scope?): ViewModelStoreOwner? {
    val sessions = koinInject<IdentitySessionScope>()
    val owner = viewModel { IdentityViewModelStores(sessions) }.owner
    return owner?.takeIf { session != null && it.scope === session && !session.closed }
}

@Composable
inline fun <reified T : ViewModel> ViewModelStoreOwner?.identityViewModel(): T? =
    this?.let { koinViewModel<T>(viewModelStoreOwner = it) }
