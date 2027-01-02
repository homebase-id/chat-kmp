package id.homebase.core.ui.navigation

import id.homebase.photobase.backup.PhotoBackupEntry
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.core.auth.AuthConnectionCoordinator
import id.homebase.core.notifications.BadgeManager
import id.homebase.core.notifications.ClearReason
import id.homebase.core.notifications.NotificationNavigationEvent
import id.homebase.core.notifications.ReadNotificationClearer
import id.homebase.core.notifications.NotificationService
import id.homebase.core.security.SecurityCheck
import id.homebase.core.updater.AppUpdates
import id.homebase.core.updater.UpdatePrompt
import id.homebase.core.updater.UpdateResult
import id.homebase.core.updater.canOfferUpdate
import id.homebase.core.upgrade.PendingUpgradeManager
import id.homebase.core.upgrade.PendingUpgradeState
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.measureTime

class AppViewModel(
    private val credentialsManager: CredentialsManager,
    private val notificationService: NotificationService,
    private val authConnectionCoordinator: AuthConnectionCoordinator,
    private val appUpdates: AppUpdates,
    private val eventBus: EventBus,
    private val pendingUpgradeManager: PendingUpgradeManager,
    private val conversationStream: ConversationStream,
    private val photoBackup: PhotoBackupEntry,
    private val securityCheck: SecurityCheck,
) : ViewModel() {
    private val _uiState = MutableStateFlow(AppUiState())
    val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()

    // Channel (not SharedFlow) so events forwarded from NotificationService are queued until
    // AppNavHost's collector attaches. A SharedFlow with replay=0 would drop events emitted
    // before the first subscriber — e.g. a notification tap processed during cold start.
    private val _navigationEvents = Channel<NotificationNavigationEvent>(Channel.BUFFERED)
    val navigationEvents: Flow<NotificationNavigationEvent> = _navigationEvents.receiveAsFlow()

    private val _openDownloadPage = Channel<String>(Channel.BUFFERED)
    val openDownloadPage: Flow<String> = _openDownloadPage.receiveAsFlow()

    private var credentialsJob: Job? = null

    // Diagnostic only. AppViewModel must be resolved with koinViewModel() so the
    // Activity's ViewModelStore owns exactly one live instance and clears it on
    // destroy. When it was resolved with koinInject() instead, every Activity
    // recreation leaked another instance whose collectNotificationEvents() kept
    // competing for NotificationService's single-consumer nav Channel — an orphan
    // winning a turn swallowed the tap. That failure was invisible in the log
    // (one "forwarded" line either way); this makes it loud.
    private val instanceId = ++instancesCreated

    init {
        liveInstances++
        if (liveInstances > 1) {
            Logger.w(tag = "AppViewModel") {
                "instance #$instanceId created while $liveInstances are live — notification " +
                    "taps will be round-robined into orphan channels. AppViewModel must be " +
                    "resolved with koinViewModel(), not koinInject()."
            }
        }
        collectNotificationEvents()
        collectUpdateAvailability()
        syncIconBadge()
        clearNotificationsOfReadChats()
        viewModelScope.launch {
            pendingUpgradeManager.state.collect { upgradeState ->
                _uiState.update { it.copy(pendingUpgrade = upgradeState) }
            }
        }
        viewModelScope.launch {
            eventBus.events.filterIsInstance<BackendEvent.DataUpgradeReturned>().collect {
                pendingUpgradeManager.checkAnew(viewModelScope)
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        liveInstances--
    }

    fun refreshData() {
        credentialsJob?.cancel()
        credentialsJob = viewModelScope.launch {
            credentialsManager.credentialsFlow.collect { credentials ->
                if (credentials != null) {
                    _uiState.update { it.copy(currentOdinId = credentials.domain) }
                    pendingUpgradeManager.checkUnlessJustStarted(viewModelScope, credentials.clientAccessToken)
                }
            }
        }
    }

    /** Called when the app enters RESUMED state. */
    fun onResumed() {
        val took = measureTime {
            notificationService.isAppInForeground = true
            authConnectionCoordinator.setForeground(true)
            refreshData()
            checkForUpdate()
            // Re-assert the real total rather than zeroing: the iOS extension has been counting
            // pushes on its own while backgrounded, and messages still unread must stay shown.
            conversationStream.currentUnreadTotal()?.let { BadgeManager.setCount(it) }
        }
        Logger.i(tag = "AppViewModel") { "onResumed took ${took.inWholeMilliseconds}ms" }
    }

    /** Called when the app leaves RESUMED state. */
    fun onPaused() {
        notificationService.isAppInForeground = false
        authConnectionCoordinator.setForeground(false)
    }

    /** Called when the app enters STARTED, focused or not: a dialog, Control Center or Face ID doesn't stop backup. */
    fun onVisible() {
        photoBackup.onAppForeground(runAfter = 10.seconds)
        securityCheck.onAppOpen(firstCheckAfter = 10.seconds)
    }

    /** Called when the app leaves STARTED. */
    fun onHidden() {
        photoBackup.onAppBackground()
        securityCheck.onAppClosed()
    }

    /** Keeps the app-icon badge in lock-step with the real unread total. */
    private fun syncIconBadge() {
        viewModelScope.launch {
            conversationStream.totalUnreadCount.collect { BadgeManager.setCount(it) }
        }
    }

    private fun clearNotificationsOfReadChats() {
        val clearer = ReadNotificationClearer(conversationStream.conversations) {
            notificationService.clearConversationNotifications(it, ClearReason.Read)
        }
        viewModelScope.launch { clearer.run() }
    }

    /** Collects notification events from NotificationService and forwards to UI. */
    private fun collectNotificationEvents() {
        viewModelScope.launch {
            notificationService.navigationEvents.collect { event ->
                Logger.i(tag = "AppViewModel") {
                    "navigationEvent forwarded (vm#$instanceId): $event"
                }
                _navigationEvents.trySend(event)
            }
        }
    }

    fun triggerUpdate() {
        if (_uiState.value.startingUpdate) return
        _uiState.update { it.copy(startingUpdate = true) }
        viewModelScope.launch {
            try {
                when (val result = appUpdates.download()) {
                    UpdateResult.Started, UpdateResult.Completed -> Unit
                    else -> {
                        Logger.w(tag = "AppViewModel") { "the update didn't start ($result), opening the download page" }
                        appUpdates.downloadPageUrl?.let { _openDownloadPage.send(it) }
                    }
                }
            } finally {
                _uiState.update { it.copy(startingUpdate = false) }
            }
        }
    }

    fun putOffUpdate() = appUpdates.later()

    private fun checkForUpdate() {
        viewModelScope.launch { appUpdates.check() }
    }

    private fun collectUpdateAvailability() {
        viewModelScope.launch {
            appUpdates.latest.collect { latest ->
                _uiState.update {
                    it.copy(
                        updateAvailable = latest.canOfferUpdate,
                        updateAvailableVersion = latest?.versionName ?: "",
                    )
                }
            }
        }
        viewModelScope.launch {
            appUpdates.prompt.collect { prompt -> _uiState.update { it.copy(updatePrompt = prompt) } }
        }
    }

    fun putOffUpgrade() = pendingUpgradeManager.later()

    private companion object {
        // Main-thread only (ViewModel construction / clearing), so plain vars.
        var instancesCreated = 0
        var liveInstances = 0
    }
}

@Immutable
data class AppUiState(
    val currentOdinId: OdinId? = null,
    val updateAvailable: Boolean = false,
    val updateAvailableVersion: String = "",
    val updatePrompt: UpdatePrompt = UpdatePrompt.None,
    val startingUpdate: Boolean = false,
    val pendingUpgrade: PendingUpgradeState = PendingUpgradeState.None,
)
