package id.homebase.core.ui.screens.domain

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.core.security.Checked
import id.homebase.core.security.SecurityCheck
import id.homebase.core.security.checked
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class YourDomainViewModel(private val securityCheck: SecurityCheck) : ViewModel() {

    private val _uiState = MutableStateFlow(YourDomainUiState())
    val uiState: StateFlow<YourDomainUiState> = _uiState.asStateFlow()

    fun check() {
        if (_uiState.value.isChecking) return
        _uiState.update { it.copy(isChecking = true) }
        viewModelScope.launch {
            val answer = checked("DNS") { securityCheck.domain() }
            _uiState.update {
                // The owner may be copying from what still shows.
                if (answer is Checked.Failed && it.dns is Checked.Answer) it.copy(recheckFailure = answer.reason, isChecking = false)
                else it.copy(dns = answer, recheckFailure = null, isChecking = false)
            }
        }
    }
}
