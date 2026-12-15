package id.homebase.chat.miniapp

import id.homebase.chat.conversationlist.ExtendPermissionUiState
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** A mini app's own sign-in, as its gate uses it: whether it needs a Set up, running one before [press]'s action, and taking one back. */
interface MiniAppSignIn {
    val needsSetUp: StateFlow<Boolean>

    /** False also while a locked start hasn't read the stored one yet. */
    val signedIn: StateFlow<Boolean>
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
) {
    val step: MiniAppStep
        get() = when (installed) {
            null -> MiniAppStep.Checking
            false -> MiniAppStep.SetUp
            true -> MiniAppStep.Installed
        }
}

/**
 * Every mini app's gate between its set-up screen and its content, on the app's own sign-in.
 * [onNotInstalled] runs each time it has no sign-in; [onInstalled] each time it's newly installed or its whole grant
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

    // The user said no to the dialog: coming back doesn't ask again while its owner lives, until the sign-in changes.
    private var declined = false

    init {
        // Ends with its owner, as a view model's addCloseable would.
        scope.coroutineContext.job.invokeOnCompletion { permissions.close() }
        scope.launch {
            combine(signIn.needsSetUp, signIn.signedIn, ::Pair).flatMapLatest { (needs, signed) ->
                declined = false
                if (!signed) {
                    permissions.forgetVerdict()
                    permissions.dismissDialog()
                }
                when {
                    // A sign-in wins: needsSetUp follows signedIn a moment later.
                    signed -> {
                        permissions.recheckPermissions()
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
                if (verdict.installed == true && (was.installed != true || verdict.granted && !was.granted)) {
                    signIn.withdraw()
                    scope.launch { onInstalled() }
                }
            }
        }
        scope.launch {
            // Without a sign-in a check can only fail.
            combine(permissions.checkFailed, signIn.needsSetUp, signIn.signedIn) { failed, needs, signed -> failed && !needs && signed }
                .collect { failed -> _state.update { it.copy(checkFailed = failed) } }
        }
        scope.launch {
            permissions.cancelled.collect {
                declined = true
                signIn.withdraw()
            }
        }
    }

    /** "Set it up": the app's Set up first when it has no sign-in, whose sign-in checks again. */
    fun setUp() = signIn.press { permissions.recheckPermissions() }

    fun retry() = permissions.recheckPermissions()

    /** Back on the screen: a permission still missing is checked again, as the owner console may have granted it. */
    fun resumed() {
        val now = _state.value
        if (now.installed == true && !now.granted && !declined && permissions.uiState.value !is ExtendPermissionUiState.ShowDialog) {
            permissions.recheckPermissions()
        }
    }

    /** The set-up screen was dismissed. */
    fun dismissed() = signIn.withdraw()
}
