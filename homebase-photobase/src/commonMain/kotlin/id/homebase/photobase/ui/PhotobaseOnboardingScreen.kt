package id.homebase.photobase.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import id.homebase.core.ui.assets.HomebaseIcons
import id.homebase.core.ui.assets.Photos
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.image.MediaQuality
import id.homebase.api.image.SendQuality
import id.homebase.chat.widget.ExtendPermissionDialog
import id.homebase.core.settings.MediaQualityOptions
import id.homebase.core.settings.photoDescription
import id.homebase.core.settings.videoDescription
import id.homebase.resources.MR
import id.homebase.resources.photobase_backup_photo_quality
import id.homebase.resources.photobase_backup_video_quality
import id.homebase.resources.photobase_check_failed
import id.homebase.resources.photobase_check_retry
import id.homebase.resources.photobase_label
import id.homebase.resources.photobase_onboarding_body_1
import id.homebase.resources.photobase_onboarding_body_2
import id.homebase.resources.photobase_onboarding_dismiss
import id.homebase.resources.photobase_onboarding_setup
import id.homebase.resources.photobase_onboarding_title
import id.homebase.resources.photobase_quality_confirm_body
import id.homebase.resources.photobase_quality_confirm_change_later
import id.homebase.resources.photobase_quality_confirm_continue
import id.homebase.resources.photobase_quality_confirm_title
import id.homebase.resources.photobase_setup_finishing
import id.homebase.resources.photobase_setup_finishing_cancel
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun PhotobaseOnboardingScreen(viewModel: PhotobaseSetupViewModel, onDismiss: () -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // The grant is checked silently on open; the dialog only appears once the user asks to set up.
    if (uiState.setupInitiated) {
        ExtendPermissionDialog(
            viewModel = viewModel.extendPermissionViewModel,
            onOpenedOwnerConsole = { viewModel.onAction(PhotobaseSetupUiAction.OpenedOwnerConsole) },
        )
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(MR.string.photobase_label)) }) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Top,
        ) {
            Icon(
                imageVector = HomebaseIcons.Photos,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(96.dp),
            )
            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(MR.string.photobase_onboarding_title),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(MR.string.photobase_onboarding_body_1),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(MR.string.photobase_onboarding_body_2),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(40.dp))
            if (uiState.checkFailed) {
                Text(
                    text = stringResource(MR.string.photobase_check_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(12.dp))
            }
            FilledTonalButton(
                onClick = { viewModel.onAction(PhotobaseSetupUiAction.SetupClicked) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(MR.string.photobase_onboarding_setup))
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(MR.string.photobase_onboarding_dismiss))
            }
        }
    }
}

@Composable
fun PhotobaseQualityConfirmScreen(viewModel: PhotobaseSetupViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(MR.string.photobase_label)) }) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 24.dp),
        ) {
            Text(
                text = stringResource(MR.string.photobase_quality_confirm_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(MR.string.photobase_quality_confirm_body),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            QualityChoices(
                quality = uiState.quality,
                onPhoto = { viewModel.onAction(PhotobaseSetupUiAction.SetPhotoQuality(it)) },
                onVideo = { viewModel.onAction(PhotobaseSetupUiAction.SetVideoQuality(it)) },
            )
            Text(
                text = stringResource(MR.string.photobase_quality_confirm_change_later),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { viewModel.onAction(PhotobaseSetupUiAction.QualityConfirmed) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            ) {
                Text(stringResource(MR.string.photobase_quality_confirm_continue))
            }
        }
    }
}

@Composable
internal fun QualityChoices(
    quality: SendQuality,
    onPhoto: (MediaQuality) -> Unit,
    onVideo: (MediaQuality) -> Unit,
    edge: Dp = 24.dp,
    rowColor: Color = ListItemDefaults.containerColor,
) {
    QualityGroup(
        title = stringResource(MR.string.photobase_backup_photo_quality),
        selected = quality.photo,
        description = { it.photoDescription },
        testTagPrefix = "confirm-photo-",
        onSelect = onPhoto,
        edge = edge,
        rowColor = rowColor,
    )
    QualityGroup(
        title = stringResource(MR.string.photobase_backup_video_quality),
        selected = quality.video,
        description = { it.videoDescription },
        testTagPrefix = "confirm-video-",
        onSelect = onVideo,
        edge = edge,
        rowColor = rowColor,
    )
}

@Composable
private fun QualityGroup(
    title: String,
    selected: MediaQuality,
    description: (MediaQuality) -> StringResource,
    testTagPrefix: String,
    onSelect: (MediaQuality) -> Unit,
    edge: Dp,
    rowColor: Color,
) {
    Spacer(Modifier.height(24.dp))
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = edge),
    )
    MediaQualityOptions(
        selected = selected,
        description = description,
        note = null,
        onSelect = onSelect,
        // Rows inset their radio 16dp themselves: on a screen it lines up with the title, in a dialog it can't.
        modifier = Modifier.fillMaxWidth().padding(horizontal = (edge - 16.dp).coerceAtLeast(0.dp)),
        testTagPrefix = testTagPrefix,
        rowColor = rowColor,
    )
}

/** Lives on the gate, not a step's screen: switching steps must not count as leaving setup. */
@Composable
fun PhotobaseSetupLifecycle(viewModel: PhotobaseSetupViewModel) {
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { viewModel.onAction(PhotobaseSetupUiAction.Paused) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onAction(PhotobaseSetupUiAction.Resumed) }
    DisposableEffect(viewModel) { onDispose { viewModel.onAction(PhotobaseSetupUiAction.SetupLeft) } }
    // Here too: the quality screen that sends the request is gone before the system's answer comes.
    val requestLibraryAccess by rememberUpdatedState(
        rememberBackupLibraryAccess { viewModel.onAction(PhotobaseSetupUiAction.LibraryAccessChanged) },
    )
    LaunchedEffect(viewModel) { viewModel.libraryAccessRequests.collect { requestLibraryAccess() } }
}

@Composable
fun PhotobaseFinishingScreen(onCancel: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
            CircularProgressIndicator()
            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(MR.string.photobase_setup_finishing),
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onCancel) { Text(stringResource(MR.string.photobase_setup_finishing_cancel)) }
        }
    }
}

@Composable
fun PhotobaseCheckingScreen(failed: Boolean, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (failed) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                Text(
                    text = stringResource(MR.string.photobase_check_failed),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = onRetry) { Text(stringResource(MR.string.photobase_check_retry)) }
            }
        } else {
            CircularProgressIndicator()
        }
    }
}
