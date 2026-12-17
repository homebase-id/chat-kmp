package id.homebase.core.ui.screens.nudge

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.storage.HostingProvider
import id.homebase.api.client.storage.StorageUsage
import id.homebase.api.client.storage.StorageUsageProvider
import id.homebase.core.session.IdentityScoped
import id.homebase.core.session.identityViewModel
import id.homebase.core.util.getUriHandler
import id.homebase.core.util.isCompactHeight
import id.homebase.resources.MR
import id.homebase.resources.public_page_nudge_action
import id.homebase.resources.public_page_nudge_body
import id.homebase.resources.public_page_nudge_later
import id.homebase.resources.public_page_nudge_never
import id.homebase.resources.public_page_nudge_title
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

internal fun StorageUsage?.publicPageProvider(): HostingProvider? =
    this?.takeIf { it.publicWebPresence == false }?.hostingProvider?.takeIf { it.upgradeUrl != null }

/**
 * The upgrade page, told they came to verify for a public page: the hosting provider signs them in and goes straight
 * to verifying, not to its plans. A provider that does not know next=verify shows its upgrade page as before.
 */
internal fun HostingProvider.verifyUrl(): String? =
    upgradeUrl?.let { url -> url + (if ('?' in url) "&" else "?") + "next=verify" }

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

    fun remindLater() = putAway(snooze::remindLater)

    fun never() = putAway(snooze::never)

    private fun putAway(record: (String) -> Unit) {
        _shown.value = false
        viewModelScope.launch(Dispatchers.Default) {
            credentialsManager.getActiveDomain()?.let { record(it.domainName) }
        }
    }
}

// One view model for every tab, so acting on the card in one puts it away in all; made on the first card.
@Composable
fun PublicPageNudge(identityViewModels: ViewModelStoreOwner?, enabled: Boolean, modifier: Modifier = Modifier) {
    if (isCompactHeight()) return
    val viewModel = identityViewModels.identityViewModel<PublicPageNudgeViewModel>() ?: return
    val provider by viewModel.provider.collectAsStateWithLifecycle()
    val shown by viewModel.shown.collectAsStateWithLifecycle()
    val uriHandler = getUriHandler()

    FloatingNudge(visible = enabled && shown && provider != null, modifier = modifier) {
        provider?.let { hosting ->
            FloatingNudgeCard(
                icon = Icons.Outlined.Public,
                title = stringResource(MR.string.public_page_nudge_title),
                body = stringResource(MR.string.public_page_nudge_body, hosting.displayName),
                action = stringResource(MR.string.public_page_nudge_action),
                later = stringResource(MR.string.public_page_nudge_later),
                never = stringResource(MR.string.public_page_nudge_never),
                onAction = {
                    hosting.verifyUrl()?.let(uriHandler::openUrl)
                    viewModel.opened()
                },
                onLater = viewModel::remindLater,
                onNever = viewModel::never,
            )
        }
    }
}
