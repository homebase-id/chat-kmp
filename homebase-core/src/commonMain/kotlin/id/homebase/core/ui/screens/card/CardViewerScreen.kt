package id.homebase.core.ui.screens.card

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.FailureKind
import id.homebase.core.util.getUriHandler
import id.homebase.resources.MR
import id.homebase.resources.action_retry
import id.homebase.resources.menu_back
import id.homebase.resources.profile_card_viewer_another
import id.homebase.resources.profile_card_viewer_failed
import id.homebase.resources.profile_card_viewer_failed_reason
import id.homebase.resources.profile_card_viewer_loading
import id.homebase.resources.profile_card_viewer_offline
import id.homebase.resources.profile_card_viewer_open_browser
import id.homebase.resources.profile_card_viewer_page_failed
import id.homebase.resources.profile_card_viewer_server_down
import id.homebase.resources.profile_card_viewer_unsupported
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CardViewerScreen(viewModel: CardViewerViewModel, onBack: () -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = getUriHandler()
    LaunchedEffect(viewModel) {
        viewModel.openUrl.collect { uriHandler.openUrl(it) }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(viewModel.odinId, maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(MR.string.menu_back))
                    }
                },
            )
        },
    ) { padding ->
        val failure = uiState.failure
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (uiState.isAnotherCard && failure == null) AnotherCardNote()
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when {
                    failure != null -> CardViewerFailureMessage(
                        message = failure.message(viewModel.odinId),
                        canRetry = failure.canRetry,
                        onRetry = viewModel::retry,
                        onOpenInBrowser = viewModel::openInBrowser,
                    )
                    else -> {
                        // Attached from the start: a page laid out in no view has no size to render at.
                        CardHostView(viewModel.host, Modifier.fillMaxSize())
                        if (!uiState.shown) {
                            val loading = stringResource(MR.string.profile_card_viewer_loading)
                            AboveCard(Modifier) { LoadingIndicator(Modifier.semantics { contentDescription = loading }) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnotherCardNote() {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(MR.string.profile_card_viewer_another),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

private val CardViewerFailure.canRetry: Boolean
    get() = when (this) {
        is CardViewerFailure.Fetch -> kind.clearsUpByItself
        is CardViewerFailure.Page -> !unsupported
    }

@Composable
private fun CardViewerFailure.message(odinId: String): String = when (this) {
    is CardViewerFailure.Page ->
        if (unsupported) stringResource(MR.string.profile_card_viewer_unsupported, odinId)
        else stringResource(MR.string.profile_card_viewer_page_failed, odinId)
    is CardViewerFailure.Fetch -> when {
        kind == FailureKind.Network -> stringResource(MR.string.profile_card_viewer_offline)
        kind == FailureKind.Server -> stringResource(MR.string.profile_card_viewer_server_down, odinId)
        reason != null -> stringResource(MR.string.profile_card_viewer_failed_reason, odinId, reason)
        else -> stringResource(MR.string.profile_card_viewer_failed, odinId)
    }
}

@Composable
private fun CardViewerFailureMessage(message: String, canRetry: Boolean, onRetry: () -> Unit, onOpenInBrowser: () -> Unit) {
    Column(
        modifier = Modifier.widthIn(max = 420.dp).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(message, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        if (canRetry) {
            Button(onClick = onRetry) { Text(stringResource(MR.string.action_retry)) }
        }
        OutlinedButton(onClick = onOpenInBrowser) {
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null)
            Text(stringResource(MR.string.profile_card_viewer_open_browser), Modifier.padding(start = 8.dp))
        }
    }
}
