package id.homebase.core.ui.screens.filesync.settings

import id.homebase.core.ui.screens.settings.NavigationBarSwitchRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.core.ui.assets.FilesyncOutlined
import id.homebase.core.ui.assets.HomebaseIcons
import id.homebase.resources.MR
import id.homebase.resources.filesync_settings_open
import id.homebase.resources.filesync_label
import id.homebase.resources.settings_filesync_icon_desc
import org.jetbrains.compose.resources.stringResource
import id.homebase.core.ui.screens.settings.AppSettingsPage

@Composable
fun FilesyncSettingsScreen(
    viewModel: FilesyncSettingsViewModel,
    onBackClick: () -> Unit,
    onOpenDrive: (() -> Unit)?,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    FilesyncSettingsUi(uiState = uiState, onAction = viewModel::onAction, onBackClick = onBackClick, onOpenDrive = onOpenDrive)
}

@Composable
fun FilesyncSettingsUi(
    uiState: FilesyncSettingsUiState,
    onAction: (FilesyncSettingsUiAction) -> Unit,
    onBackClick: () -> Unit,
    onOpenDrive: (() -> Unit)? = null,
) {
    AppSettingsPage(
        title = stringResource(MR.string.filesync_label),
        onBack = onBackClick,
        first = {
            onOpenDrive?.let { open ->
                SettingsRow(
                    modifier = Modifier.testTag("filesyncOpenButton"),
                    icon = HomebaseIcons.FilesyncOutlined,
                    title = stringResource(MR.string.filesync_settings_open),
                    action = SettingsRowAction.Navigate(open),
                )
            }
            NavigationBarSwitchRow(
                modifier = Modifier.testTag("filesyncIconToggle"),
                title = stringResource(MR.string.settings_filesync_icon_desc),
                checked = uiState.iconVisible,
                onCheckedChange = { onAction(FilesyncSettingsUiAction.SetIconVisible(it)) },
                icon = HomebaseIcons.FilesyncOutlined,
            )
        },
    )
}
