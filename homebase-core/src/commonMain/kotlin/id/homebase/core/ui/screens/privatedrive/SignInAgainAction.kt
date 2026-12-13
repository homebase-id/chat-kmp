package id.homebase.core.ui.screens.privatedrive

import id.homebase.api.youauth.AppRegistrationParams
import id.homebase.core.privatedrive.PrivateDriveOptIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** A view model's sign-in again: [open] carries the browser URL, and [failed] says whether it couldn't start. */
class SignInAgainAction(
    private val optIn: PrivateDriveOptIn,
    private val scope: CoroutineScope,
    private val failed: (Boolean) -> Unit,
) {
    // Opened by the composition showing now, not one from before a rotation; kept until one collects it.
    private val _open = Channel<String>(Channel.CONFLATED)
    val open: Flow<String> = _open.receiveAsFlow()

    fun start(setUp: List<AppRegistrationParams> = emptyList()) {
        failed(false)
        scope.launch { optIn.signInAgain(open = { _open.send(it) }, failed = { failed(true) }, setUp = setUp) }
    }
}
