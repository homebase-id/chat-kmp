package id.homebase.core.ui.screens.nudge

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.storage.HostingProvider
import id.homebase.api.client.storage.StorageUsage
import id.homebase.api.client.storage.StorageUsageProvider
import id.homebase.core.session.IdentityScoped
import id.homebase.core.util.getUriHandler
import id.homebase.resources.MR
import id.homebase.resources.public_page_nudge_action
import id.homebase.resources.public_page_nudge_body
import id.homebase.resources.public_page_nudge_dismiss
import id.homebase.resources.public_page_nudge_title
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

internal fun StorageUsage?.publicPageProvider(): HostingProvider? =
    this?.takeIf { it.publicWebPresence == false }?.hostingProvider?.takeIf { it.upgradeUrl != null }

class PublicPageNudgeViewModel(
    private val plan: StorageUsageProvider,
    private val credentialsManager: CredentialsManager,
) : ViewModel(), IdentityScoped {
    private val snooze = NudgeSnooze("public_page")
    private val _provider = MutableStateFlow<HostingProvider?>(null)
    val provider: StateFlow<HostingProvider?> = _provider.asStateFlow()
    private val _shown = MutableStateFlow(false)
    val shown: StateFlow<Boolean> = _shown.asStateFlow()

    init {
        viewModelScope.launch {
            val identity = credentialsManager.getActiveDomain()?.domainName ?: return@launch
            if (snooze.isSnoozed(identity)) return@launch
            // Its own request, not StorageQuota's: that keeps the previous identity's plan when a refresh fails.
            val usage = runCatching { plan.getUsage() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
            _provider.value = usage.publicPageProvider()
            _shown.value = true
        }
    }

    // Until the next session, which knows whether verifying worked.
    fun opened() {
        _shown.value = false
    }

    fun dismissed() {
        _shown.value = false
        viewModelScope.launch(Dispatchers.Default) {
            credentialsManager.getActiveDomain()?.let { snooze.dismiss(it.domainName) }
        }
    }
}

@Composable
fun PublicPageNudge(enabled: Boolean, viewModel: PublicPageNudgeViewModel = koinViewModel()) {
    val provider by viewModel.provider.collectAsStateWithLifecycle()
    val shown by viewModel.shown.collectAsStateWithLifecycle()
    val uriHandler = getUriHandler()
    val motion = MaterialTheme.motionScheme

    AnimatedVisibility(
        visible = enabled && shown && provider != null,
        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
    ) {
        provider?.let { hosting ->
            FloatingNudgeCard(
                icon = Icons.Outlined.Public,
                title = stringResource(MR.string.public_page_nudge_title),
                body = stringResource(MR.string.public_page_nudge_body, hosting.displayName),
                action = stringResource(MR.string.public_page_nudge_action),
                dismiss = stringResource(MR.string.public_page_nudge_dismiss),
                onAction = {
                    hosting.upgradeUrl?.let(uriHandler::openUrl)
                    viewModel.opened()
                },
                onDismiss = viewModel::dismissed,
            )
        }
    }
}
