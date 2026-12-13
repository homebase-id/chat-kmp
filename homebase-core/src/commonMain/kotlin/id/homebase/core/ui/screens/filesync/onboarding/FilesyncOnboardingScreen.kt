package id.homebase.core.ui.screens.filesync.onboarding

import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import id.homebase.core.ui.screens.privatedrive.AppSetUpButton
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import id.homebase.chat.widget.ExtendPermissionDialog
import id.homebase.core.ui.screens.filesync.FilesyncUiAction
import id.homebase.core.ui.screens.filesync.FilesyncViewModel
import id.homebase.core.ui.screens.filesync.components.FilesyncDesktopAppCard
import id.homebase.resources.MR
import id.homebase.resources.filesync_check_failed
import id.homebase.resources.filesync_label
import id.homebase.resources.filesync_onboarding_body_1
import id.homebase.resources.filesync_onboarding_body_2
import id.homebase.resources.filesync_onboarding_dismiss
import id.homebase.resources.filesync_onboarding_setup
import id.homebase.resources.filesync_onboarding_title
import org.jetbrains.compose.resources.stringResource
import id.homebase.core.ui.assets.Filesync
import id.homebase.core.ui.assets.HomebaseIcons

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesyncOnboardingScreen(
    viewModel: FilesyncViewModel,
    setupInitiated: Boolean,
    checkFailed: Boolean,
    onDismiss: () -> Unit,
) {
    // The grant is checked silently on open; the dialog only appears once the user asks to set up.
    if (setupInitiated) ExtendPermissionDialog(viewModel = viewModel.extendPermissionViewModel)
    val signIn = rememberSignInAgainLauncher(viewModel.setUp)
    val signInFailed by viewModel.setUp.failed.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { viewModel.onAction(FilesyncUiAction.Paused) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onAction(FilesyncUiAction.Resumed) }
    // Left for another tab, or set up meanwhile: only leaving Chat itself resumes setup.
    DisposableEffect(viewModel) { onDispose { viewModel.onAction(FilesyncUiAction.SetupLeft) } }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(MR.string.filesync_label)) }) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .wrapContentWidth()
                .widthIn(max = 640.dp)
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Top,
        ) {
            Icon(
                imageVector = HomebaseIcons.Filesync,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(96.dp),
            )
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = stringResource(MR.string.filesync_onboarding_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(MR.string.filesync_onboarding_body_1),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(MR.string.filesync_onboarding_body_2),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(40.dp))
            if (checkFailed) {
                Text(
                    text = stringResource(MR.string.filesync_check_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(modifier = Modifier.height(12.dp))
            }
            AppSetUpButton(MR.string.filesync_onboarding_setup, signInFailed, signIn, onSetUp = { viewModel.onAction(FilesyncUiAction.SetupClicked) })
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(
                onClick = {
                    viewModel.onAction(FilesyncUiAction.Dismissed)
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(MR.string.filesync_onboarding_dismiss))
            }
            Spacer(modifier = Modifier.height(32.dp))
            FilesyncDesktopAppCard()
        }
    }
}
