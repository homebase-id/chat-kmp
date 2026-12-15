package id.homebase.chat.miniapp

import id.homebase.chat.conversationlist.ExtendPermissionUiState
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A mini app's own sign-in, as its gate uses it: whether it needs a Set up, running one before [press]'s action, and taking one back. */
interface MiniAppSignIn {
    val needsSetUp: StateFlow<Boolean>

    /** The sign-in in use, null without one, also while a locked start hasn't read the stored one yet. */
    val token: StateFlow<String?>

    /** The [token] the user said no to the permission dialog on, the same for every screen of the app. */
    val declinedOn: MutableStateFlow<String?>
    fun press(action: suspend () -> Unit)
    fun withdraw()
}

enum class MiniAppStep { Checking, SetUp, Installed }

/**
 * [installed]: null until the app's own check has answered on its own sign-in; false while it has no sign-in to check
 * with. An installed app missing a permission is still installed: its content shows, with the dialog asking on top.
 */
data class MiniAppGateState(
    val installed: Boolean? = null,
    val granted: Boolean = false,
    val checkFailed: Boolean = false,
    val declined: Boolean = false,
) {
    /** The dialog won't come back by itself after a no, so the screen offers it. */
    val asksAgain: Boolean get() = installed == true && !granted && declined

    val step: MiniAppStep
        get() = when (installed) {
            null -> MiniAppStep.Checking
            false -> MiniAppStep.SetUp
            true -> MiniAppStep.Installed
        }
}

/**
 * Every mini app's gate between its set-up screen and its content, on the app's own sign-in.
 * newly there, one run at a time and not inline, so the content doesn't wait on it: it only does what the grant allows.
 * newly there, not inline, so the content doesn't wait on it: it only does what the grant allows.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MiniAppGate(
    val permissions: ExtendPermissionViewModel,
    private val signIn: MiniAppSignIn,
    private val scope: CoroutineScope,
    private val onNotInstalled: () -> Unit = {},
    private val onInstalled: suspend () -> Unit = {},
) {
    private val _state = MutableStateFlow(MiniAppGateState())
    val state: StateFlow<MiniAppGateState> = _state.asStateFlow()

    // A no stands until the sign-in changes or the user asks again.
    private val declined get() = signIn.token.value.let { it != null && it == signIn.declinedOn.value }

    private val installing = Mutex()

    init {
        // Ends with its owner, as a view model's addCloseable would.
        scope.coroutineContext.job.invokeOnCompletion { permissions.close() }
        scope.launch {
            combine(signIn.needsSetUp, signIn.token, ::Pair).flatMapLatest { (needs, token) ->
                if (token == null) {
                    permissions.forgetVerdict()
                    permissions.dismissDialog()
                }
                when {
                    // A sign-in wins: needsSetUp follows the token a moment later.
                    token != null -> {
                        check()
                        combine(permissions.permissionsChecked, permissions.permissionsGranted) { checked, granted ->
                            MiniAppGateState(installed = true.takeIf { checked }, granted = checked && granted)
                        }
                    }
                    needs -> {
                        onNotInstalled()
                        flowOf(MiniAppGateState(installed = false))
                    }
                    else -> flowOf(MiniAppGateState())
                }
            }.collect { verdict ->
                val was = _state.value
                _state.update { it.copy(installed = verdict.installed, granted = verdict.granted) }
                // A grant answers the no.
                if (verdict.granted) signIn.declinedOn.value = null
                if (verdict.installed == true && (was.installed != true || verdict.granted && !was.granted)) {
                    signIn.withdraw()
                    scope.launch { installing.withLock { onInstalled() } }
                }
            }
        }
        scope.launch {
            // Without a sign-in a check can only fail.
            combine(permissions.checkFailed, signIn.needsSetUp, signIn.token) { failed, needs, token -> failed && !needs && token != null }
                .collect { failed -> _state.update { it.copy(checkFailed = failed) } }
        }
        scope.launch {
            combine(signIn.token, signIn.declinedOn) { token, declinedOn -> token != null && token == declinedOn }
                .collect { declined -> _state.update { it.copy(declined = declined) } }
        }
        scope.launch {
            permissions.cancelled.collect {
                signIn.declinedOn.value = signIn.token.value
                signIn.withdraw()
            }
        }
    }

    /** "Set it up": the app's Set up first when it has no sign-in, whose sign-in checks again. */
    fun setUp() {
        signIn.declinedOn.value = null
        signIn.press { permissions.recheckPermissions() }
    }

    /** Try again, and the banner's ask again after a no. */
    fun retry() {
        signIn.declinedOn.value = null
        permissions.recheckPermissions()
    }

    /** Until the whole grant is there: writing, as a share into the app does, needs it. */
    suspend fun granted() {
        state.first { it.granted }
    }

    /** Back on the screen: a permission still missing is checked again, as the owner console may have granted it. */
    fun resumed() {
        val now = _state.value
        if (now.installed == true && !now.granted) check()
    }

    // After a no the dialog doesn't come back; one already up stays up while it checks.
    private fun check() = when {
        declined -> {
            permissions.dismissDialog()
            permissions.recheckQuietly()
        }
        permissions.uiState.value is ExtendPermissionUiState.ShowDialog -> permissions.recheckQuietly()
        else -> permissions.recheckPermissions()
    }

    /** The set-up screen was dismissed. */
    fun dismissed() = signIn.withdraw()
}
