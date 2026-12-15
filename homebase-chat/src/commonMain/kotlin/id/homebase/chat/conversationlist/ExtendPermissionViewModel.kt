package id.homebase.chat.conversationlist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.youauth.MissingPermissionsResult
import id.homebase.api.youauth.PermissionCheckResult
import id.homebase.api.youauth.PermissionExtensionConfig
import id.homebase.api.youauth.PermissionExtensionManager
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.api.youauth.TargetDriveAccessRequest
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

class ExtendPermissionViewModel(
    private val securityContextProvider: SecurityContextProvider,
    private val credentialsManager: CredentialsManager,
    private val eventBus: EventBus,
    private val config: PermissionExtensionConfig,
    private val autoCheck: Boolean = true,
    private val recheckOnAuthorizationFailure: Boolean = true,
    /** False: [uiState] stays Idle and a check only fetches the verdict; the caller derives its dialog from [missing]. */
    private val showsDialog: Boolean = true,
) : ViewModel(), AutoCloseable {

    // Never in a ViewModelStore: the owning view model's addCloseable ends it.
    override fun close() = viewModelScope.cancel()

    private val _uiState = MutableStateFlow<ExtendPermissionUiState>(ExtendPermissionUiState.Idle)
    val uiState: StateFlow<ExtendPermissionUiState> = _uiState.asStateFlow()

    private val _permissionsGranted = MutableStateFlow(false)
    val permissionsGranted: StateFlow<Boolean> = _permissionsGranted.asStateFlow()

    private val _missing = MutableStateFlow<ExtendPermissionUiState.ShowDialog?>(null)

    /** What the last verdict found missing, as the dialog shows it; null when nothing is, or no verdict stands. */
    val missing: StateFlow<ExtendPermissionUiState.ShowDialog?> = _missing.asStateFlow()

    private val _unreadableDrives = MutableStateFlow<List<TargetDriveAccessRequest>>(emptyList())

    /** Of the config's drives, those the last verdict's grant can't read. */
    val unreadableDrives: StateFlow<List<TargetDriveAccessRequest>> = _unreadableDrives.asStateFlow()

    /**
     * Flips to true once [checkPermissions] has actually completed against the active
     * credentials at least once. Lets callers (e.g. the feed webview) wait for a
     * permissions verdict before loading content that would otherwise hit the network
     * with insufficient grants. Stale-VM, no-credentials and unreachable-security-context
     * outcomes do not flip this.
     */
    private val _permissionsChecked = MutableStateFlow(false)
    val permissionsChecked: StateFlow<Boolean> = _permissionsChecked.asStateFlow()

    /** The last check couldn't reach a verdict (security context unreachable, or it threw); a recheck clears it. */
    private val _checkFailed = MutableStateFlow(false)
    val checkFailed: StateFlow<Boolean> = _checkFailed.asStateFlow()

    /**
     * Credentials token captured on the first successful check. If the active credentials'
     * token ever differs from this (because a leaked VM from a previous sign-in is still
     * collecting eventBus events after logout/login — including a logout/login as the same
     * identity), [checkPermissions] no-ops so the stale VM can't push state into a
     * composable that may still be observing it. Token is used instead of domain because
     * the domain is the same across re-logins of the same identity.
     */
    private var boundToken: String? = null

    /**
     * One-shot signal for the host screen to navigate the user back to the chat tab
     * (or clear the selected conversation, if already there) when they explicitly
     * cancel — either by tapping Cancel on the dialog or by aborting the owner-console
     * flow (`status=canceled`). Emitted on a SharedFlow so the screen consumes it
     * exactly once per cancel.
     */
    private val _cancelled = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** The user said no, in the dialog or in the owner console; confirming the dialog is not a cancel. */
    val cancelled: SharedFlow<Unit> = _cancelled.asSharedFlow()

    private val _returned = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Back from the owner console with an answer, without [showsDialog]: the caller checks again. */
    val returned: SharedFlow<Unit> = _returned.asSharedFlow()

    private val _navigateAwayRequest = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val navigateAwayRequest: SharedFlow<Unit> = _navigateAwayRequest.asSharedFlow()

    /**
     * Latest result from [PermissionExtensionManager.getMissingPermissions]. Held so the
     * dialog's confirm-click can rebuild the extend-permission URL with a freshly
     * resolved `returnUrl` (which on JVM may need to start a new callback server if
     * the previous one was stopped).
     */
    private var lastMissingResult: MissingPermissionsResult? = null

    private var checkGeneration = 0

    // Without the dialog: each check's place in line, and the newest applied on its token, so an older one can't undo it.
    private var verdictSequence = 0L
    private var appliedToken: String? = null
    private var appliedSequence = 0L

    init {
        if (autoCheck) {
            viewModelScope.launch { checkPermissions(showsDialog) }
        }

        if (recheckOnAuthorizationFailure) viewModelScope.launch { recheckOnAuthorizationFailures() }

        viewModelScope.launch {
            eventBus.events
                .filterIsInstance<BackendEvent.PermissionsExtensionReturned>()
                .filter { answersMe(it.requester) }
                .collect {
                    Logger.i(tag = TAG) { "Permissions-extension return — rechecking" }
                    if (showsDialog) recheckPermissions() else _returned.tryEmit(Unit)
                }
        }

        viewModelScope.launch {
            eventBus.events
                .filterIsInstance<BackendEvent.PermissionsExtensionCanceled>()
                .filter { answersMe(it.requester) }
                .collect {
                    Logger.i(tag = TAG) {
                        "Permissions-extension canceled — dismissing dialog, requesting nav-away"
                    }
                    // Dismiss without rechecking — the user already said "no thanks"
                    // in the owner console, so re-prompting with the same dialog would
                    // just be the second of two cancel taps.
                    _uiState.value = ExtendPermissionUiState.Dismissed
                    _cancelled.tryEmit(Unit)
                    _navigateAwayRequest.tryEmit(Unit)
                }
        }
    }

    fun callbackUrl(): String = config.callbackUrl()

    val appName: String get() = config.appName

    // Another mini-app's answer isn't ours; an untagged return (an older URL) is everyone's.
    private fun answersMe(requester: String?) = requester == null || requester == config.requester

    /**
     * With [dialog], the latest check wins: a slow one finishing last must not replace a newer verdict or bring a
     * dismissed dialog back. Without, a result (verdict or failure) on the token still in use stands unless a newer check on it
     * was applied first, and one on an older token is dropped.
     */
    private suspend fun checkPermissions(dialog: Boolean = true) {
        if (dialog && _uiState.value is ExtendPermissionUiState.Dismissed) return
        val generation = if (dialog) ++checkGeneration else checkGeneration
        val sequence = ++verdictSequence
        var checkedToken: String? = null
        suspend fun stale() = if (dialog) {
            generation != checkGeneration
        } else {
            credentialsManager.getActiveCredentials()?.clientAccessToken != checkedToken || appliedToken == checkedToken && appliedSequence > sequence
        }
        fun applied() {
            appliedToken = checkedToken
            appliedSequence = sequence
        }
        _checkFailed.value = false
        try {
            val active = credentialsManager.getActiveCredentials()
            if (active == null) {
                Logger.d(tag = TAG) { "No active credentials — skipping permission check" }
                if (generation == checkGeneration) _checkFailed.value = true
                return
            }
            val activeDomain = active.domain.domainName
            val activeToken = active.clientAccessToken
            checkedToken = activeToken
            // Rebind on a token change; do not give up. This used to return, which disabled the
            // VM permanently: after a logout/login the app token is new, so every later check was
            // skipped and the PREVIOUS identity's verdict stayed live. The app then reported
            // "not set up" for an identity that was set up, and its buttons did nothing, because
            // recheckPermissions() returned here before doing any work.
            //
            // The verdict is cleared first: until the new token has actually been checked, the
            // honest answer is "not known", never the old identity's answer.
            val bound = boundToken
            if (bound != activeToken) {
                if (bound != null) {
                    Logger.i(tag = TAG) {
                        "App token changed (domain=$activeDomain) — rebinding and re-checking permissions"
                    }
                    _permissionsGranted.value = false
                    _permissionsChecked.value = false
                }
                boundToken = activeToken
            }
            val manager = PermissionExtensionManager(securityContextProvider, activeDomain)

            val result = manager.getMissingPermissions(config)
            if (stale()) return
            applied()
            when (result) {
                // An unreachable security context is not a grant. Leaving _permissionsChecked
                // false is the point: a wrong verdict cached here would be treated as final
                // for the rest of the session.
                PermissionCheckResult.Unknown -> {
                    Logger.w(tag = TAG) {
                        "Security context unavailable — permissions left unverified"
                    }
                    _checkFailed.value = true
                }

                is PermissionCheckResult.Missing -> {
                    val details = result.details
                    Logger.i(tag = TAG) {
                        "Missing permissions detected: drives=${details.missingDrives.map { it.name.ifEmpty { it.alias } }}, permissions=${details.missingPermissions.size}"
                    }
                    lastMissingResult = details
                    _unreadableDrives.value = details.unreadableDrives
                    _permissionsGranted.value = false
                    val missing = ExtendPermissionUiState.ShowDialog(
                        appName = config.appName,
                        missingDriveAliases = details.missingDrives.map { it.alias },
                        missingAppPermissions = details.missingPermissions.isNotEmpty(),
                    )
                    _missing.value = missing
                    _checkFailed.value = false
                    if (dialog) _uiState.value = missing
                    _permissionsChecked.value = true
                }

                PermissionCheckResult.AllGranted -> {
                    Logger.d(tag = TAG) { "All permissions are granted" }
                    lastMissingResult = null
                    _unreadableDrives.value = emptyList()
                    _missing.value = null
                    _checkFailed.value = false
                    _permissionsGranted.value = true
                    _permissionsChecked.value = true
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (stale()) {
                Logger.w(throwable = e, tag = TAG) { "Superseded permission check failed: ${e.message}" }
                return
            }
            applied()
            Logger.e(throwable = e, tag = TAG) { "Error checking permissions: ${e.message}" }
            _checkFailed.value = true
        }
    }

    fun recheckPermissions() {
        _uiState.value = ExtendPermissionUiState.Idle
        // Note: we deliberately do NOT reset _permissionsChecked here. Once a check has
        // completed against the current credentials, callers (e.g. the feed webview
        // gate) should keep seeing a stable verdict. Resetting it here would make
        // every ON_RESUME / event-bus-triggered recheck unmount any UI gated on
        // "permissions checked" and reload from scratch.
        viewModelScope.launch { checkPermissions() }
    }

    /** Without [showsDialog]: the verdict on the token in use, which the caller may wait for. */
    suspend fun refreshNow() = checkPermissions(dialog = false)

    fun refresh() {
        viewModelScope.launch { refreshNow() }
    }

    fun cancelDialog() {
        dismissDialog()
        _cancelled.tryEmit(Unit)
    }

    /** The app signed out: the last verdict was its old token's, and none stands until a check on the next one. */
    /** Checks again on every drive the grant can't read, for as long as it's collected. */
    suspend fun recheckOnAuthorizationFailures() {
        eventBus.events
            .filterIsInstance<BackendEvent.DriveAuthorizationFailed>()
            // Every drive of a revoked grant 403s in the same round: one check answers them all.
            .conflate()
            .collect { checkPermissions(showsDialog) }
    }

    fun forgetVerdict() {
        checkGeneration++
        boundToken = null
        _missing.value = null
        _unreadableDrives.value = emptyList()
        _permissionsGranted.value = false
        _permissionsChecked.value = false
    }

    fun dismissDialog() {
        checkGeneration++
        _uiState.value = ExtendPermissionUiState.Dismissed
    }

    /**
     * Builds the extend-permission URL freshly at the moment of the user's click —
     * this re-evaluates [PermissionExtensionConfig.returnUrl] so the URL carries the
     * live callback-server port (and, on JVM, restarts the server if it was stopped).
     * Returns null if no missing-permissions result is cached (shouldn't happen while
     * the dialog is shown).
     */
    fun buildExtendPermissionUrl(): String? = lastMissingResult?.buildExtendPermissionUrl?.invoke()

    companion object {
        private const val TAG = "ExtendPermissionViewModel"
    }
}

/** UI state for the extend permission dialog. */
sealed interface ExtendPermissionUiState {
    /** Initial state — permission check in progress or all permissions granted. */
    data object Idle : ExtendPermissionUiState

    /** Missing permissions detected, dialog should be shown. */
    data class ShowDialog(
        val appName: String,
        val missingDriveAliases: List<String> = emptyList(),
        val missingAppPermissions: Boolean = false,
    ) : ExtendPermissionUiState

    /** User dismissed the dialog. */
    data object Dismissed : ExtendPermissionUiState
}
