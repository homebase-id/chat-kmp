package id.homebase.core.ui.screens.feed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.youauth.AppSession
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.settings.UserPreferences
import id.homebase.resources.MR
import id.homebase.resources.feed_web_needs_set_up
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class FeedViewModel(
    private val feed: AppSession,
    private val userPreferences: UserPreferences,
    val feedExtendPermissionViewModel: ExtendPermissionViewModel,
) : ViewModel() {

    private val _uiState = MutableStateFlow(FeedUiState())
    val uiState: StateFlow<FeedUiState> = _uiState.asStateFlow()

    private val _reloadEvent = MutableSharedFlow<Unit>()
    val reloadEvent: SharedFlow<Unit> = _reloadEvent.asSharedFlow()

    private var systemDark: Boolean? = null

    init {
        addCloseable(feedExtendPermissionViewModel)
        observePermissionGrants()
        // Feed's token changes on its sign-in again or sign-out; the page must not keep the old one.
        viewModelScope.launch {
            feed.signIn.drop(1).collect {
                feedExtendPermissionViewModel.recheckPermissions()
                if (systemDark != null) loadFeed()
            }
        }
    }

    private fun observePermissionGrants() {
        viewModelScope.launch {
            feedExtendPermissionViewModel.permissionsGranted
                .filter { it }
                .collect {
                    if (_uiState.value.credentialsReady) {
                        _reloadEvent.emit(Unit)
                    }
                }
        }
    }

    fun onAction(action: FeedUiAction) {
        when (action) {
            FeedUiAction.RetryClicked -> loadFeed()
            FeedUiAction.PageStarted -> _uiState.update { it.copy(isLoading = true) }
            FeedUiAction.PageFinished -> _uiState.update { it.copy(isLoading = false) }
            is FeedUiAction.PageError -> _uiState.update {
                it.copy(isLoading = false, error = action.message)
            }
        }
    }

    fun updateSystemDarkMode(isSystemDark: Boolean) {
        val firstReport = systemDark == null
        systemDark = isSystemDark
        if (firstReport) {
            loadFeed()
            return
        }
        val effectiveDark = resolveIsDark(userPreferences.theme, isSystemDark)
        val current = _uiState.value
        if (current.isDarkMode != effectiveDark) {
            _uiState.update { it.copy(isDarkMode = effectiveDark) }
            if (current.credentialsReady) {
                rebuildInjectionScript()
            }
        }
    }

    private fun loadFeed() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            try {
                val credentials = feed.readyCredentials() ?: run {
                    val needsSetUp = TranslationUtil.getString(MR.string.feed_web_needs_set_up)
                    _uiState.update { it.copy(isLoading = false, credentialsReady = false, error = needsSetUp) }
                    return@launch
                }
                val isDark = resolveIsDark(userPreferences.theme, systemDark == true)
                _uiState.update {
                    it.copy(
                        feedUrl = "https://${credentials.domain.domainName}/apps/feed",
                        injectionScript = buildFeedInjectionScript(credentials, isDark),
                        isDarkMode = isDark,
                        credentialsReady = true,
                    )
                }
            } catch (e: Exception) {
                Logger.e(e, tag = TAG) { "Failed to load feed credentials" }
                val errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "Failed to load feed credentials."
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        credentialsReady = false,
                        error = errorMessage,
                    )
                }
            }
        }
    }

    private fun rebuildInjectionScript() {
        viewModelScope.launch {
            try {
                val credentials = feed.readyCredentials() ?: return@launch
                _uiState.update { it.copy(injectionScript = buildFeedInjectionScript(credentials, it.isDarkMode)) }
            } catch (e: Exception) {
                Logger.e(e, tag = TAG) { "Failed to rebuild injection script" }
            }
        }
    }

    private companion object {
        private const val TAG = "FeedViewModel"
    }
}

/** Escape a string for safe inclusion in a JS single-quoted string literal. */
private fun escapeForJs(value: String): String =
    value.replace("\\", "\\\\").replace("'", "\\'")

internal fun buildFeedInjectionScript(credentials: ApiCredentials, isDark: Boolean): String {
    val safeSecret = escapeForJs(credentials.sharedSecret.base64Encode())
    val safeToken = escapeForJs(credentials.clientAccessToken)
    return """
        (function() {
            try {
                localStorage.setItem('APPS_feed', '$safeSecret');
                localStorage.setItem('BX0900_feed', '$safeToken');
                localStorage.setItem('client_type', 'react-native-v2');
                localStorage.setItem('prefersDark', '${if (isDark) "1" else "0"}');
            } catch(e) { console.error('Feed injection error:', e); }
        })();
    """.trimIndent()
}
