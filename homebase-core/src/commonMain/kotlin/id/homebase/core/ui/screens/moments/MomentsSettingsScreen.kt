package id.homebase.core.ui.screens.moments

import id.homebase.core.ui.screens.settings.NavigationBarSwitchRow
import id.homebase.core.settings.SendQualityRows
import id.homebase.core.ui.screens.settings.IncomingMediaSaveGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.resources.MR
import id.homebase.resources.moments_settings_open
import id.homebase.resources.moments_settings_section
import id.homebase.resources.moments_settings_show_icon
import org.jetbrains.compose.resources.stringResource
import id.homebase.core.ui.screens.settings.AppSettingsPage
import id.homebase.core.widget.SettingsGroup

@Composable
fun MomentsSettingsScreen(
    viewModel: MomentsSettingsViewModel,
    onBackClick: () -> Unit,
    onOpenMoments: (() -> Unit)?,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    MomentsSettingsUi(uiState = uiState, onAction = viewModel::onAction, onBackClick = onBackClick, onOpenMoments = onOpenMoments)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MomentsSettingsUi(
    uiState: MomentsSettingsUiState,
    onAction: (MomentsSettingsUiAction) -> Unit,
    onBackClick: () -> Unit,
    onOpenMoments: (() -> Unit)? = null,
) {
    AppSettingsPage(
        title = stringResource(MR.string.moments_settings_section),
        onBack = onBackClick,
        first = {
            onOpenMoments?.let { open ->
                SettingsRow(
                    icon = Icons.Outlined.AutoAwesome,
                    title = stringResource(MR.string.moments_settings_open),
                    action = SettingsRowAction.Navigate(open),
                )
            }
            NavigationBarSwitchRow(
                title = stringResource(MR.string.moments_settings_show_icon),
                checked = uiState.iconVisible,
                onCheckedChange = { onAction(MomentsSettingsUiAction.SetIconVisible(it)) },
                icon = Icons.Outlined.AutoAwesome,
            )
        },
    ) {
        SettingsGroup { SendQualityRows(quality = uiState.quality, onChange = { onAction(MomentsSettingsUiAction.SetQuality(it)) }) }
        if (uiState.savesInBackground) {
            IncomingMediaSaveGroup(
                checked = uiState.autoSaveIncomingMedia,
                onCheckedChange = { onAction(MomentsSettingsUiAction.SetAutoSaveIncomingMedia(it)) },
            )
        }
    }
}
