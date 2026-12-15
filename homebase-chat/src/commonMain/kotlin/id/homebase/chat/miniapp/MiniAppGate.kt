package id.homebase.chat.miniapp

import id.homebase.chat.conversationlist.ExtendPermissionUiState
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.util.compareStringUuId
import kotlin.coroutines.cancellation.CancellationException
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
import kotlin.uuid.Uuid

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
 * [onNotInstalled] runs each time it has no sign-in; [onInstalled] once it's installed and its grant reads [ownDrive],
 * and again when the whole grant lands: one run at a time and not inline, so the content doesn't wait on it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MiniAppGate(
    val permissions: ExtendPermissionViewModel,
    private val signIn: MiniAppSignIn,
    private val scope: CoroutineScope,
    /** The app's own drive, which [onInstalled] mounts: it waits until the grant reads it, or every device 403s on it. */
    private val ownDrive: TargetDrive? = null,
    private val onNotInstalled: () -> Unit = {},
    private val onInstalled: suspend () -> Unit = {},
) {
    private data class Verdict(val installed: Boolean?, val granted: Boolean = false, val ready: Boolean = false)

    private val _state = MutableStateFlow(MiniAppGateState())
    val state: StateFlow<MiniAppGateState> = _state.asStateFlow()

    // A no stands until the sign-in changes or the user asks again.
    private val declined get() = signIn.token.value.let { it != null && it == signIn.declinedOn.value }

    private val installing = Mutex()
    private val hookFailed = MutableStateFlow(false)
    private var ready = false

    init {
        // Ends with its owner, as a view model's addCloseable would.
        scope.coroutineContext.job.invokeOnCompletion { permissions.close() }
        scope.launch {
            var checkedOn: String? = null
            combine(signIn.needsSetUp, signIn.token, ::Pair).flatMapLatest { (needs, token) ->
                if (token == null) {
                    permissions.forgetVerdict()
                    permissions.dismissDialog()
                } else if (checkedOn != null && checkedOn != token) {
                    // Another sign-in straight from this one: its own check answers, not the last one's.
                    permissions.forgetVerdict()
                }
                checkedOn = token
                // A sign-in again keeps the content up while its check runs.
                val stays = token != null && _state.value.installed == true
                when {
                    // A sign-in wins: needsSetUp follows the token a moment later.
                    token != null -> {
                        check()
                        combine(permissions.permissionsChecked, permissions.permissionsGranted, permissions.unreadableDrives) { checked, granted, unreadable ->
                            val reads = ownDrive == null || unreadable.none { it.alias.sameDrive(ownDrive.alias) && it.type.sameDrive(ownDrive.type) }
                            Verdict(installed = true.takeIf { checked || stays }, granted = checked && granted, ready = checked && reads)
                        }
                    }
                    needs -> {
                        onNotInstalled()
                        flowOf(Verdict(installed = false))
                    }
                    else -> flowOf(Verdict(installed = null))
                }
            }.collect { verdict ->
                val was = _state.value
                _state.update { it.copy(installed = verdict.installed, granted = verdict.granted) }
                // A grant answers the no.
                if (verdict.granted) signIn.declinedOn.value = null
                if (verdict.installed == true && verdict.ready && (!ready || verdict.granted && !was.granted)) {
                    signIn.withdraw()
                    install()
                }
                ready = verdict.ready
            }
        }
        scope.launch {
            // Without a sign-in a check can only fail.
            combine(permissions.checkFailed, hookFailed, signIn.needsSetUp, signIn.token) { failed, hook, needs, token -> (failed || hook) && !needs && token != null }
                .collect { failed -> _state.update { it.copy(checkFailed = failed) } }
        }
        scope.launch {
            combine(signIn.token, signIn.declinedOn) { token, declinedOn -> token != null && token == declinedOn }
                .collect { declined ->
                    _state.update { it.copy(declined = declined) }
                    // A no on another screen of the app closes this one's dialog too.
                    if (declined && permissions.uiState.value is ExtendPermissionUiState.ShowDialog) permissions.dismissDialog()
                }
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
        if (hookFailed.value) install()
        permissions.recheckPermissions()
    }

    // One run at a time; a failure is the check's failure, with its Try again.
    private fun install() = scope.launch {
        installing.withLock {
            try {
                onInstalled()
                hookFailed.value = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = "MiniAppGate") { "Setting up the installed app failed: ${e.message}" }
                hookFailed.value = true
            }
        }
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

private fun String.sameDrive(id: Uuid) = compareStringUuId(this, id.toString())
