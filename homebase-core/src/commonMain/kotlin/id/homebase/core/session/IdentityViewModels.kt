package id.homebase.core.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import org.koin.core.error.ClosedScopeException
import org.koin.core.scope.Scope
import org.koin.dsl.ScopeDSL
import org.koin.dsl.onClose

/**
 * Store for view models that belong to the signed-in identity but outlive any one screen, such
 * as those the navigation bar shares with its tabs.
 *
 * It lives in the identity's Koin scope: made when the session opens, cleared when it closes. A
 * view model kept here is never built while signed out, never sees another identity, and
 * survives what the session survives (an Android configuration change, a recomposition).
 * The window's own store does none of that: it outlives sign-in, sign-out and identity switches.
 */
class IdentityViewModelStoreOwner : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

/** Registers [IdentityViewModelStoreOwner]; call inside `scope(IdentitySessionQualifier)`. */
fun ScopeDSL.identityViewModelStore() {
    scoped { IdentityViewModelStoreOwner() } onClose { it?.viewModelStore?.clear() }
}

/** The store of [session], or null while signed out or once [session] has closed. */
@Composable
fun rememberIdentityViewModelStoreOwner(session: Scope?): ViewModelStoreOwner? = remember(session) {
    try {
        session?.takeUnless { it.closed }?.get<IdentityViewModelStoreOwner>()
    } catch (_: ClosedScopeException) {
        // Logout closes the scope off the main thread, so it can close between the check and the get.
        null
    }
}
