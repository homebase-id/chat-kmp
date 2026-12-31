package id.homebase.core.ui.screens.security

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.security.SecurityProvider
import id.homebase.api.client.security.ShardRequest
import id.homebase.core.security.Checked
import id.homebase.core.security.SecurityCheck
import id.homebase.core.security.checked
import id.homebase.core.security.orNull
import id.homebase.core.util.FailureReason
import id.homebase.resources.MR
import id.homebase.resources.security_monthly_report_failed
import id.homebase.resources.security_reject_failed
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

class SecurityViewModel(
    private val security: SecurityProvider,
    private val securityCheck: SecurityCheck,
    private val credentialsManager: CredentialsManager,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SecurityUiState())
    val uiState: StateFlow<SecurityUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<SecurityUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<SecurityUiEvent> = _events.asSharedFlow()

    private var checkJob: Job? = null
    private var leftForOwnerConsole = false
    private var changes = 0

    init {
        viewModelScope.launch {
            val identity = credentialsManager.getActiveDomain()
            _uiState.update { it.copy(identity = identity) }
        }
        check()
    }

    fun onAction(action: SecurityUiAction) {
        when (action) {
            SecurityUiAction.CheckAgainClicked -> check()
            is SecurityUiAction.MonthlyReportChanged -> changeMonthlyReport(action.on)
            is SecurityUiAction.RejectClicked -> reject(action.request)
            SecurityUiAction.OwnerConsoleOpened -> leftForOwnerConsole = true
            SecurityUiAction.CameBack -> if (leftForOwnerConsole) {
                leftForOwnerConsole = false
                check()
            }
        }
    }

    private fun check() {
        checkJob?.cancel()
        checkJob = viewModelScope.launch {
            _uiState.update { it.copy(isChecking = true) }
            var failure: FailureReason? = null
            // What the server answered earlier says more than that it doesn't answer now.
            fun <T> Checked<T>.orEarlier(earlier: Checked<T>): Checked<T> {
                if (this !is Checked.Failed || earlier !is Checked.Answer) return this
                failure = reason
                return earlier
            }
            coroutineScope {
                launch {
                    if (_uiState.value.recovery is Checked.Checking) {
                        // The live check waits for the trusted people's servers; the stored one fills the page meanwhile.
                        val stored = checked("stored recovery info") { security.getRecoveryInfo(live = false) }
                        if (stored is Checked.Answer) _uiState.update { it.copy(recovery = stored) }
                    }
                    val answer = checked("recovery info") { securityCheck.recovery() }
                    _uiState.update { it.copy(recovery = answer.orEarlier(it.recovery), recheckFailure = failure ?: it.recheckFailure) }
                }
                launch {
                    val answer = unchanged { checked("recovery requests") { securityCheck.requests() } }
                    _uiState.update { it.copy(requests = answer.orEarlier(it.requests), recheckFailure = failure ?: it.recheckFailure) }
                }
                launch {
                    val answer = unchanged { checked("monthly report") { security.isMonthlyReportOn() } }
                    _uiState.update { it.copy(monthlyReport = answer.orEarlier(it.monthlyReport), recheckFailure = failure ?: it.recheckFailure) }
                }
            }
            _uiState.update { it.copy(isChecking = false, recheckFailure = failure) }
        }
    }

    /** [ask]'s answer, asked again when the owner changed something meanwhile: it may be from before that. */
    private suspend fun <T> unchanged(ask: suspend () -> T): T {
        while (true) {
            uiState.first { !it.isChanging }
            val before = changes
            val answer = ask()
            if (changes == before) return answer
        }
    }

    private fun changeMonthlyReport(on: Boolean) {
        if (_uiState.value.isChangingMonthlyReport) return
        changes++
        _uiState.update { it.copy(isChangingMonthlyReport = true) }
        viewModelScope.launch {
            val result = checked("changing the monthly report") { security.setMonthlyReport(on) }
            _uiState.update {
                it.copy(
                    monthlyReport = if (result is Checked.Answer) Checked.Answer(on) else it.monthlyReport,
                    isChangingMonthlyReport = false,
                )
            }
            if (result is Checked.Failed) _events.tryEmit(SecurityUiEvent.Failed(MR.string.security_monthly_report_failed, result.reason))
        }
    }

    private fun reject(request: ShardRequest) {
        if (request.shardId in _uiState.value.rejecting) return
        changes++
        _uiState.update { it.copy(rejecting = it.rejecting + request.shardId) }
        viewModelScope.launch {
            val result = checked("rejecting a recovery request") { security.rejectShardRequest(request) }
            val now = _uiState.updateAndGet { state ->
                val left = state.requests.orNull()?.takeIf { result is Checked.Answer }?.minus(request)
                state.copy(requests = left?.let { Checked.Answer(it) } ?: state.requests, rejecting = state.rejecting - request.shardId)
            }
            if (result is Checked.Failed) _events.tryEmit(SecurityUiEvent.Failed(MR.string.security_reject_failed, result.reason))
            else now.requests.orNull()?.let { securityCheck.requestsLeft(now.identity, it) }
        }
    }
}
