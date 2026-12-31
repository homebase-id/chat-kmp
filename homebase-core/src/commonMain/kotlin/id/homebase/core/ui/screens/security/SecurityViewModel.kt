package id.homebase.core.ui.screens.security

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.security.SecurityProvider
import id.homebase.api.client.security.ShardRequest
import id.homebase.core.security.Checked
import id.homebase.core.security.SecurityCheck
import id.homebase.core.security.checkFailureReason
import id.homebase.core.security.checked
import id.homebase.core.security.orNull
import id.homebase.resources.MR
import id.homebase.resources.security_monthly_report_failed
import id.homebase.resources.security_reject_failed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
            coroutineScope {
                launch {
                    val answer = checked("recovery info") { securityCheck.recovery() }
                    _uiState.update { it.copy(recovery = answer) }
                }
                launch {
                    val answer = checked("recovery requests") { securityCheck.requests() }
                    _uiState.update { it.copy(requests = answer) }
                }
                launch {
                    val answer = checked("monthly report") { security.isMonthlyReportOn() }
                    _uiState.update { it.copy(monthlyReport = answer) }
                }
            }
            _uiState.update { it.copy(isChecking = false) }
        }
    }

    private fun changeMonthlyReport(on: Boolean) {
        if (_uiState.value.isChangingMonthlyReport) return
        _uiState.update { it.copy(isChangingMonthlyReport = true) }
        viewModelScope.launch {
            try {
                security.setMonthlyReport(on)
                _uiState.update { it.copy(monthlyReport = Checked.Answer(on)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "changing the monthly report to $on failed" }
                _events.tryEmit(SecurityUiEvent.Failed(MR.string.security_monthly_report_failed, e.checkFailureReason()))
            } finally {
                _uiState.update { it.copy(isChangingMonthlyReport = false) }
            }
        }
    }

    private fun reject(request: ShardRequest) {
        if (request.shardId in _uiState.value.rejecting) return
        _uiState.update { it.copy(rejecting = it.rejecting + request.shardId) }
        viewModelScope.launch {
            try {
                securityCheck.reject(request, left = _uiState.value.requests.orNull().orEmpty() - request)
                _uiState.update { state ->
                    val left = state.requests.orNull()?.minus(request)
                    state.copy(requests = left?.let { Checked.Answer(it) } ?: state.requests)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "rejecting recovery request ${request.shardId} failed" }
                _events.tryEmit(SecurityUiEvent.Failed(MR.string.security_reject_failed, e.checkFailureReason()))
            } finally {
                _uiState.update { it.copy(rejecting = it.rejecting - request.shardId) }
            }
        }
    }

    private companion object {
        const val TAG = "Security"
    }
}
