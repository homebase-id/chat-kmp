package id.homebase.core.ui.screens.nudge

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.window.core.layout.WindowSizeClass
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.storage.HostingProvider
import id.homebase.api.client.storage.StorageQuota
import id.homebase.api.client.storage.StorageUsage
import id.homebase.core.session.IdentityScoped
import id.homebase.core.util.getUriHandler
import id.homebase.resources.MR
import id.homebase.resources.public_page_nudge_action
import id.homebase.resources.public_page_nudge_body
import id.homebase.resources.public_page_nudge_dismiss
import id.homebase.resources.public_page_nudge_title
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

/** The hosting provider to get a public page from, while the nudge is shown; null hides it. */
internal fun publicPageNudge(usage: StorageUsage?, snoozed: Boolean): HostingProvider? =
    usage?.takeIf { it.publicWebPresence == false && !snoozed }?.hostingProvider?.takeIf { it.upgradeUrl != null }

/** Asks the server once per session; opening the page hides it until the next one, which knows whether it worked. */
class PublicPageNudgeViewModel(
    private val storageQuota: StorageQuota,
    private val credentialsManager: CredentialsManager,
    private val snooze: NudgeSnooze = NudgeSnooze(NAME),
) : ViewModel(), IdentityScoped {
    private val _provider = MutableStateFlow<HostingProvider?>(null)
    val provider: StateFlow<HostingProvider?> = _provider.asStateFlow()

    init {
        viewModelScope.launch {
            val usage = storageQuota.refresh()
            val identity = credentialsManager.getActiveDomain()?.domainName ?: return@launch
            _provider.value = publicPageNudge(usage, snooze.isSnoozed(identity))
        }
    }

    fun opened() {
        _provider.value = null
    }

    fun dismissed() {
        _provider.value = null
        viewModelScope.launch {
            credentialsManager.getActiveDomain()?.let { snooze.dismiss(it.domainName) }
        }
    }

    companion object {
        const val NAME = "public_page"
    }
}

/** The public-page nudge, for the chat list's floating slot; [enabled] false while another prompt has the screen. */
@Composable
fun PublicPageNudge(enabled: Boolean, viewModel: PublicPageNudgeViewModel = koinViewModel()) {
    val provider by viewModel.provider.collectAsStateWithLifecycle()
    val uriHandler = getUriHandler()
    val motion = MaterialTheme.motionScheme
    // A landscape phone has no room under the list for it.
    val tallEnough = currentWindowAdaptiveInfoV2().windowSizeClass
        .isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)
    // The last provider stays drawn while the card animates out.
    val last = remember { mutableStateOf(provider) }
    provider?.let { SideEffect { last.value = it } }
    val shown = provider ?: last.value

    AnimatedVisibility(
        visible = enabled && tallEnough && provider != null,
        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
        exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
    ) {
        shown?.let { hosting ->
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
