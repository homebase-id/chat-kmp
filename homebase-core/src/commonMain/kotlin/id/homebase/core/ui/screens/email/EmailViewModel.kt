package id.homebase.core.ui.screens.email

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.mail.MailProvider
import id.homebase.api.client.mail.MailboxStatusResult
import id.homebase.api.client.storage.StorageQuota
import id.homebase.api.client.storage.StorageUsage
import id.homebase.api.youauth.AppSession
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.core.config.emailLabeledDrive
import id.homebase.core.email.EmailPreferences
import id.homebase.core.email.Thunderbird
import id.homebase.core.email.launchMailClient
import id.homebase.core.privatedrive.EmailPrivateDrive
import id.homebase.core.privatedrive.PrivateDriveOptIn
import id.homebase.core.privatedrive.PrivateDriveState
import id.homebase.core.security.SecurityCheck
import id.homebase.core.security.checkFailureReason
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.core.ui.screens.email.setup.EmailSetupStep
import id.homebase.core.ui.screens.privatedrive.AppSetUp
import id.homebase.core.util.OwnerConsolePage
import id.homebase.core.util.ownerConsoleUrl
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Email setup's entry screen. Its whole job in this state is deciding which of three things the
 * user sees — "this server has no email", onboarding, or setup-in-progress — and getting the
 * email drive mounted when they say yes.
 *
 * Activation is never a local flag: it is the drive's mount state via [OptionalDriveActivation],
 * so it agrees across the user's devices.
 */
class EmailViewModel(
    private val emailPreferences: EmailPreferences,
    private val optionalDriveActivation: OptionalDriveActivation,
    private val mailProvider: MailProvider,
    private val securityCheck: SecurityCheck,
    private val storageQuota: StorageQuota,
    private val emailStream: EmailStream,
    private val credentialsManager: CredentialsManager,
    private val privateDriveOptIn: PrivateDriveOptIn,
    private val emailSession: AppSession,
    val setUp: AppSetUp,
    val gate: MiniAppGate,
) : ViewModel() {

    companion object {
        private const val TAG = "EmailViewModel"
        private val HEALTH_REUSE = 15.minutes
        private val PLAN_WAIT = 5.seconds
    }

    /** When the last health answer arrived; HomeShown reuses one younger than [HEALTH_REUSE]. */
    private var lastHealthCheck: TimeSource.Monotonic.ValueTimeMark? = null
    private var healthJob: Job? = null
    private var repairJob: Job? = null

    /** Refreshes overlap, and an older answer never replaces a newer one. */
    private var refreshes = 0
    private var landed = 0

    private val _uiState = MutableStateFlow(EmailUiState())
    val uiState: StateFlow<EmailUiState> = _uiState.asStateFlow()

    /** Not in [uiState], which the app's frame collects from the start. */
    val privateDrive: StateFlow<PrivateDriveState> = privateDriveOptIn.stateOnPage(EmailPrivateDrive, viewModelScope)

    private val _events = MutableSharedFlow<EmailUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<EmailUiEvent> = _events.asSharedFlow()

    init {
        // The drive changes what the server reports, so re-ask.
        viewModelScope.launch { gate.state.map { it.hookRun }.distinctUntilChanged().drop(1).filterNotNull().collect { refreshStatus() } }
        viewModelScope.launch {
            optionalDriveActivation.isActivatedFlow(emailLabeledDrive).collect { activated ->
                _uiState.update { it.copy(driveActivated = activated) }
            }
        }

        // AppModule notes onPostAuthenticated is deferred and often skipped on a warm relaunch,
        // so the stream is started here too rather than trusting it.
        emailStream.start()

        // This ViewModel is constructed by AppNavHost at composition — before login. Asking the
        // server anything then throws on missing credentials and leaves the screen stuck on an
        // error until the user retries by hand, so wait for credentials instead. Re-firing when
        // they change also refreshes after a login or an identity switch, which is when the
        // answer is most likely to have changed.
        viewModelScope.launch {
            // On an identity switch, collectLatest cancels the previous identity's status call
            // and the reset drops everything it already answered, so none of it is shown (or
            // copied from) under the new identity. The drive field has its own flow.
            // A re-emission for the same identity (a token refresh), or Email's own sign-in
            // arriving (its Set up, a late keychain read: the mailbox is asked on it), only re-asks.
            var identity = credentialsManager.credentialsFlow.value?.domain
            combine(credentialsManager.credentialsFlow, setUp.signedIn) { credentials, _ -> credentials }.collectLatest { credentials ->
                if (credentials?.domain != identity) {
                    identity = credentials?.domain
                    healthJob?.cancel()
                    repairJob?.cancel()
                    lastHealthCheck = null
                    landed = refreshes + 1
                    _uiState.update { EmailUiState(driveActivated = it.driveActivated) }
                }
                if (credentials != null) {
                    refreshStatusNow()
                }
            }
        }
    }

    private val setupStepSource = SetupStepSource(viewModelScope, _uiState, gate.verdict, emailStream.credentials, gate.firstSync)

    /**
     * Where setup has got to, derived from the four signals rather than remembered. Recomputed
     * whenever any of them changes, which is what makes an interrupted setup resume itself.
     */
    val setup: StateFlow<EmailSetup> = setupStepSource.setup

    /** The step as of the latest status write, for setup's advance check. */
    fun currentSetupStep(): EmailSetupStep = setupStepSource.current()

    fun onAction(action: EmailUiAction) {
        when (action) {
            EmailUiAction.SetupClicked -> gate.setUp()

            EmailUiAction.DismissOnboardingClicked -> viewModelScope.launch {
                gate.dismissed()
                emailPreferences.setIconVisible(false)
                _events.tryEmit(EmailUiEvent.CloseOnboarding)
            }

            EmailUiAction.RefreshStatusClicked -> refreshStatus()

            EmailUiAction.CameBack -> viewModelScope.launch { refreshStatusNow(keepShownOnFailure = true) }

            EmailUiAction.CheckPlanAgainClicked -> viewModelScope.launch {
                val answered = refreshStatusNow(keepShownOnFailure = true)
                if (!answered || _uiState.value.offer == EmailOffer.Unread) _events.tryEmit(EmailUiEvent.ServerUnreachable)
            }

            EmailUiAction.CheckHealthClicked -> checkHealth()

            EmailUiAction.RepairClicked -> repair()

            // The home re-enters composition on every return from a sub-screen; each check costs
            // the server uncached DNS lookups and a relay call, so a recent answer is reused.
            EmailUiAction.HomeShown -> {
                val fresh = lastHealthCheck?.let { it.elapsedNow() < HEALTH_REUSE } == true
                if (!fresh) checkHealth()
            }

            EmailUiAction.OpenMailClientClicked -> viewModelScope.launch {
                val client = Thunderbird.client
                // False means not installed — say so rather than appearing to do nothing.
                if (!launchMailClient(client)) {
                    _events.tryEmit(EmailUiEvent.MailClientUnavailable(client.displayName))
                }
            }

            EmailUiAction.MakePrivate ->
                privateDriveOptIn.makePrivateUrl(EmailPrivateDrive, gate.grant.config.callbackUrl())
                    ?.let { _events.tryEmit(EmailUiEvent.OpenOwnerConsole(it)) }

            EmailUiAction.SignInAgain -> setUp.signInAgain()
        }
    }

    /**
     * Ask the server whether email actually works.
     *
     * Every check runs server-side, from the same services the owner console's Email tab uses,
     * and the verdict (`severity`, `brokenRecords`) arrives already decided. Nothing is
     * recomputed here on purpose: two clients deriving "healthy" from raw records would
     * eventually disagree about the same identity, and the one that disagreed quietly would be
     * the one people trusted.
     */
    fun checkHealth() {
        if (healthJob?.isActive == true) return
        val graded = _uiState.value.repair
        healthJob = viewModelScope.launch {
            _uiState.update { it.copy(isCheckingHealth = true, healthError = null) }
            try {
                val health = securityCheck.emailHealth()
                val overtaken = _uiState.value.let { it.isRepairing || it.repair !== graded }
                if (!overtaken) lastHealthCheck = TimeSource.Monotonic.markNow()
                _uiState.update { state ->
                    // What it published is graded by this answer; records left to add by hand still are,
                    // and a repair that landed since this check began isn't graded yet.
                    val repair = if (state.repair !== graded) state.repair
                    else graded?.takeIf { !it.dnsRecordsWritten }?.copy(relayError = null)
                    state.copy(health = health, repair = repair, isCheckingHealth = false)
                }
            } catch (e: CancellationException) {
                // An identity switch: the reset already cleared this check's state.
                throw e
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "email health check failed: ${e.message}" }
                _uiState.update {
                    it.copy(isCheckingHealth = false, healthError = EmailError.HealthUnavailable)
                }
            }
        }
    }

    private fun repair() {
        if (_uiState.value.isRepairing) return
        _uiState.update { it.copy(isRepairing = true, repair = null, repairFailed = false) }
        repairJob = viewModelScope.launch {
            try {
                val result = mailProvider.publishDnsRecords()
                // What it found before the repair is old now.
                lastHealthCheck = null
                _uiState.update { it.copy(repair = result, isRepairing = false) }
            } catch (e: CancellationException) {
                // An identity switch: the reset already cleared this repair's state.
                throw e
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = TAG) { "email repair failed: ${e.message}" }
                _uiState.update { it.copy(isRepairing = false, repairFailed = true) }
                _events.tryEmit(EmailUiEvent.RepairFailed(e.checkFailureReason()))
            }
        }
    }

    fun ownerConsoleUrl(page: OwnerConsolePage): String? =
        credentialsManager.credentialsFlow.value?.domain?.ownerConsoleUrl(page)

    fun refreshStatus() {
        viewModelScope.launch { refreshStatusNow() }
    }

    /** Awaitable form: setup needs the new status before deciding what to do next. False when the server didn't answer. */
    suspend fun refreshStatusNow(keepShownOnFailure: Boolean = false): Boolean {
            val refresh = ++refreshes
            _uiState.update { it.copy(isCheckingServer = true, statusError = null) }
            try {
                val status = mailProvider.getStatus()
                // Before the status shows, so the buttons don't come in after the text.
                if (status.emailPlan() != EmailPlan.Included) withTimeoutOrNull(PLAN_WAIT) { readOffer().join() }
                if (refresh < landed) return true
                landed = refresh
                _uiState.update { it.copy(serverStatus = status, statusError = null, isCheckingServer = false) }
                // Remembered for the toolbar, which has to decide before this call can finish.
                emailPreferences.setServerSupportsMail(status.tenantMailEnabled)

                // Only once email is actually on: before that there is no mailbox to ask about,
                // and a failure here must not make the whole screen look broken.
                // A failed call is "did not report", the same answer as a server that does not
                // count; null stays "not asked yet".
                // On Email's own sign-in, which may not be there yet.
                if (status.activated && emailSession.signedIn) {
                    val mailbox = runCatching { mailProvider.getMailboxStatus() }
                        .getOrElse {
                            if (it is CancellationException) throw it
                            MailboxStatusResult(available = false)
                        }
                    _uiState.update { it.copy(mailboxStatus = mailbox) }
                } else if (!emailSession.signedIn) {
                    // Not one from a sign-in since gone: the bar's unread badge reads it.
                    _uiState.update { it.copy(mailboxStatus = null) }
                }
                return true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A failed call is not the same answer as "this server has no email" — the user
                // is told to retry rather than told their server does not support it.
                Logger.w(tag = TAG, throwable = e) { "mail status failed" }
                if (refresh < landed) return false
                _uiState.update {
                    it.copy(
                        isCheckingServer = false,
                        statusError = if (keepShownOnFailure && it.serverStatus != null) null else EmailError.StatusUnavailable,
                    )
                }
            }
            return false
        }

    // Its own job: a caller that stops waiting still gets the offer when it lands. It stays once email is in the plan,
    // as the screen that offered it is still fading out.
    private fun readOffer(): Job {
        fun show(usage: StorageUsage?) {
            if (usage != null) _uiState.update { it.copy(offer = usage.upgradeProvider?.let(EmailOffer::Provider) ?: EmailOffer.AskHost) }
        }
        show(storageQuota.state.value.usage)
        return viewModelScope.launch { show(storageQuota.refresh()) }
    }
}
