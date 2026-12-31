package id.homebase.core.ui.screens.domain

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.security.SecurityProvider
import id.homebase.core.security.checked
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class YourDomainViewModel(private val security: SecurityProvider) : ViewModel() {

    private val _uiState = MutableStateFlow(YourDomainUiState())
    val uiState: StateFlow<YourDomainUiState> = _uiState.asStateFlow()

    init {
        check()
    }

    fun check() {
        if (_uiState.value.isChecking) return
        _uiState.update { it.copy(isChecking = true) }
        viewModelScope.launch {
            val answer = checked("DNS") { security.getDnsHealth() }
            _uiState.update { it.copy(dns = answer, isChecking = false) }
        }
    }
}
