package id.homebase.core.ui.screens.settings

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import id.homebase.core.ui.assets.HomebaseIcons
import id.homebase.core.ui.assets.PhotosOutlined
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.ui.screens.privatedrive.AppSetUpButton
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import id.homebase.core.widget.SettingsGroup
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.core.widget.SettingsTopBar
import id.homebase.photobase.ui.BackupSettingsSection
import id.homebase.photobase.ui.PhotobaseCheckingScreen
import id.homebase.photobase.ui.PhotobaseFinishingScreen
import id.homebase.photobase.ui.PhotobaseOnboardingScreen
import id.homebase.photobase.ui.PhotobaseQualityConfirmScreen
import id.homebase.photobase.ui.PhotobaseSettingsViewModel
import id.homebase.photobase.ui.PhotobaseSetupLifecycle
import id.homebase.photobase.ui.PhotobaseSetupStep
import id.homebase.photobase.ui.PhotobaseSetupUiAction
import id.homebase.photobase.ui.PhotobaseSetupViewModel
import id.homebase.photobase.ui.PushIntervalRow
import id.homebase.resources.MR
import id.homebase.resources.photobase_label
import id.homebase.resources.photobase_onboarding_setup
import id.homebase.resources.photobase_settings_open
import id.homebase.resources.settings_photobase_icon_desc
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

internal class PhotoBackupLinks(val onOpenStatus: () -> Unit, val onOpenKeepOpen: () -> Unit)

@Composable
internal fun PhotobaseSettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    // Null where photo backup doesn't exist: desktop and web.
    backup: PhotoBackupLinks?,
    // Null when the page was opened from Photos itself.
    onOpenPhotos: (() -> Unit)?,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    if (backup == null) {
        PhotobaseSettingsUi(uiState, viewModel::onAction, onBack, onOpenPhotos, intervalRow = null, backupSection = null)
    } else {
        PhotobaseSetupGate(onDismiss = onBack) {
            val photobaseViewModel: PhotobaseSettingsViewModel = koinViewModel()
            val photobaseUiState by photobaseViewModel.uiState.collectAsStateWithLifecycle()
            val snackbar = remember { SnackbarHostState() }
            PhotobaseSettingsUi(
                uiState = uiState,
                onAction = viewModel::onAction,
                onBack = onBack,
                onOpenPhotos = onOpenPhotos,
                intervalRow = { PushIntervalRow(photobaseUiState, photobaseViewModel::onAction) },
                backupSection = {
                    BackupSettingsSection(
                        viewModel = koinViewModel(),
                        onOpenStatus = backup.onOpenStatus,
                        onOpenKeepOpen = backup.onOpenKeepOpen,
                        snackbar = snackbar,
                    )
                },
                snackbar = snackbar,
            )
        }
    }
}

@Composable
internal fun PhotobaseSetupGate(onDismiss: () -> Unit, installed: @Composable () -> Unit) {
    val photos = koinViewModel<PhotosSetUpViewModel>()
    val setUp = photos.setUp
    val viewModel: PhotobaseSetupViewModel = koinViewModel { parametersOf(photos.signIn) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val signIn = rememberSignInAgainLauncher(setUp)
    val signInFailed by setUp.failed.collectAsStateWithLifecycle()
    PhotobaseSetupLifecycle(viewModel)
    Crossfade(
        targetState = uiState.step,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
    ) { step ->
        when (step) {
            PhotobaseSetupStep.Checking -> PhotobaseCheckingScreen(
                failed = uiState.checkFailed,
                onRetry = { viewModel.onAction(PhotobaseSetupUiAction.RetryCheck) },
            )
            PhotobaseSetupStep.Onboarding -> PhotobaseOnboardingScreen(
                viewModel = viewModel,
                onDismiss = {
                    viewModel.onAction(PhotobaseSetupUiAction.Dismissed)
                    onDismiss()
                },
                setUpButton = {
                    AppSetUpButton(MR.string.photobase_onboarding_setup, signInFailed, signIn) {
                        viewModel.onAction(PhotobaseSetupUiAction.SetupClicked)
                    }
                },
            )
            PhotobaseSetupStep.Finishing -> PhotobaseFinishingScreen(
                onCancel = { viewModel.onAction(PhotobaseSetupUiAction.FinishingCancelled) },
            )
            PhotobaseSetupStep.ConfirmQuality -> PhotobaseQualityConfirmScreen(viewModel = viewModel)
            PhotobaseSetupStep.Installed -> installed()
        }
    }
}

@Composable
internal fun PhotobaseSettingsUi(
    uiState: SettingsUiState,
    onAction: (SettingsUiAction) -> Unit,
    onBack: () -> Unit,
    onOpenPhotos: (() -> Unit)?,
    intervalRow: (@Composable () -> Unit)?,
    backupSection: (@Composable () -> Unit)?,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
) {
    Scaffold(
        topBar = { SettingsTopBar(title = stringResource(MR.string.photobase_label), onBack = onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SettingsGroup(Modifier.widthIn(max = AppsContentMaxWidth).padding(16.dp)) {
                onOpenPhotos?.let { open ->
                    SettingsRow(
                        modifier = Modifier.testTag("photobaseOpenButton"),
                        icon = HomebaseIcons.PhotosOutlined,
                        title = stringResource(MR.string.photobase_settings_open),
                        action = SettingsRowAction.Navigate(open),
                    )
                }
                NavigationBarSwitchRow(
                    modifier = Modifier.testTag("photobaseIconToggle"),
                    title = stringResource(MR.string.settings_photobase_icon_desc),
                    checked = uiState.photobaseIconVisible,
                    onCheckedChange = { onAction(SettingsUiAction.SetPhotobaseIconVisible(it)) },
                    icon = HomebaseIcons.PhotosOutlined,
                )
                intervalRow?.invoke()
            }
            backupSection?.let { section ->
                Column(modifier = Modifier.widthIn(max = AppsContentMaxWidth).fillMaxWidth()) { section() }
            }
        }
    }
}
