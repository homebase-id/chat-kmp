package id.homebase.core.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.error.ClosedScopeException
import org.koin.core.scope.Scope
import org.koin.dsl.ScopeDSL
import org.koin.dsl.onClose

/** View models of the signed-in identity: cleared when its session scope closes, unlike the window's store. */
class IdentityViewModelStoreOwner : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

/** Call inside `scope(IdentitySessionQualifier)`. */
fun ScopeDSL.identityViewModelStore() {
    scoped { IdentityViewModelStoreOwner() } onClose { it?.viewModelStore?.clear() }
}

@Composable
fun rememberIdentityViewModelStoreOwner(session: Scope?): ViewModelStoreOwner? = remember(session) {
    try {
        session?.get<IdentityViewModelStoreOwner>()
    } catch (_: ClosedScopeException) {
        // Logout closes the scope off the main thread, so it can be closed by the time this runs.
        null
    }
}

@Composable
inline fun <reified T : ViewModel> ViewModelStoreOwner?.identityViewModel(): T? =
    this?.let { koinViewModel<T>(viewModelStoreOwner = it) }
