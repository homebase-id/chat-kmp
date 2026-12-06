package id.homebase.core.ui.screens.vault.settings

import id.homebase.core.ui.screens.settings.NavigationBarSwitchRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.resources.MR
import id.homebase.resources.vault_settings_biometrics
import id.homebase.resources.vault_settings_biometrics_unavailable
import id.homebase.resources.vault_settings_open
import id.homebase.resources.vault_settings_section
import id.homebase.resources.vault_settings_show_icon
import org.jetbrains.compose.resources.stringResource
import id.homebase.core.ui.screens.settings.AppSettingsPage
import id.homebase.core.widget.SettingsGroup

@Composable
fun VaultSettingsScreen(
    viewModel: VaultSettingsViewModel,
    onBackClick: () -> Unit,
    // Null when there's nothing to open: the page was opened from Vault itself.
    onOpenVault: (() -> Unit)?,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    VaultSettingsUi(
        uiState = uiState,
        onAction = { action ->
            if (action is VaultSettingsUiAction.OpenVaultClicked) onOpenVault?.invoke()
            else viewModel.onAction(action)
        },
        onBackClick = onBackClick,
        showOpenVault = onOpenVault != null,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultSettingsUi(
    uiState: VaultSettingsUiState,
    onAction: (VaultSettingsUiAction) -> Unit,
    onBackClick: () -> Unit,
    showOpenVault: Boolean = true,
) {
    AppSettingsPage(
        title = stringResource(MR.string.vault_settings_section),
        onBack = onBackClick,
        first = {
            if (showOpenVault) {
                SettingsRow(
                    icon = Icons.Outlined.Lock,
                    title = stringResource(MR.string.vault_settings_open),
                    action = SettingsRowAction.Navigate {
                        onAction(VaultSettingsUiAction.OpenVaultClicked)
                    },
                )
            }
            NavigationBarSwitchRow(
                title = stringResource(MR.string.vault_settings_show_icon),
                checked = uiState.iconVisible,
                onCheckedChange = { onAction(VaultSettingsUiAction.SetIconVisible(it)) },
                icon = Icons.Outlined.Lock,
            )
        },
    ) {
        if (uiState.showBiometricsRow) {
            SettingsGroup {
                SettingsRow(
                    icon = Icons.Outlined.Fingerprint,
                    title = stringResource(MR.string.vault_settings_biometrics),
                    supportingText = if (uiState.deviceAuthAvailable) {
                        null
                    } else {
                        stringResource(MR.string.vault_settings_biometrics_unavailable)
                    },
                    action = SettingsRowAction.Toggle(
                        checked = uiState.biometricsEnabled,
                        onCheckedChange = { onAction(VaultSettingsUiAction.SetBiometricsEnabled(it)) },
                    ),
                )
            }
        }
    }
}
