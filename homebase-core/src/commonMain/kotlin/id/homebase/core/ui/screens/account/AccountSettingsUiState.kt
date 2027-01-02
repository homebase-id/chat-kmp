package id.homebase.core.ui.screens.account

import id.homebase.api.client.storage.StorageUsage
import id.homebase.core.security.Checked

data class AccountSettingsUiState(
    /** The identity's plan and storage, from GET /api/v2/plan; null when the server has no hosting plans. */
    val usage: StorageUsage? = null,
    val isFull: Boolean = false,
    val isLoading: Boolean = true,
    /** "How to upgrade" was tapped: the dialog saying where the owner is going (or who to contact) is open */
    val showUpgradeDialog: Boolean = false,
    /** When the account is deleted, in ms since 1970; an answer of null says no deletion is scheduled. */
    val plannedDeletion: Checked<Long?> = Checked.Checking,
    val uiEvent: AccountSettingsUiEvent? = null,
)

sealed interface AccountSettingsUiAction {
    data object SeeWhatEachAppStoresClicked : AccountSettingsUiAction
    data object HowToUpgradeClicked : AccountSettingsUiAction
    data object UpgradeContinueClicked : AccountSettingsUiAction
    data object PublicPageClicked : AccountSettingsUiAction
    data object UpgradeDialogDismissed : AccountSettingsUiAction

    /** The owner went to schedule or cancel the deletion there. */
    data object DeletionPageOpened : AccountSettingsUiAction
    data object CameBack : AccountSettingsUiAction
}

/**
 * Continue in the upgrade dialog: close it and open the hosting provider's upgrade page. The identity builds that
 * address (who the owner is, which host), so it is opened exactly as given; without one there is nothing to open.
 */
internal fun AccountSettingsUiState.afterUpgradeContinue(): AccountSettingsUiState =
    opening(usage?.hostingProvider?.upgradeUrl).copy(showUpgradeDialog = false)

internal fun AccountSettingsUiState.afterPublicPageClicked(): AccountSettingsUiState =
    opening(usage?.hostingProvider?.verifyUrl)

private fun AccountSettingsUiState.opening(url: String?): AccountSettingsUiState =
    copy(uiEvent = url?.let(AccountSettingsUiEvent::OpenUrl) ?: uiEvent)

sealed interface AccountSettingsUiEvent {
    data class OpenUrl(val url: String) : AccountSettingsUiEvent
}
