package id.homebase.core.ui.screens.filesync.settings

data class FilesyncSettingsUiState(
    val iconVisible: Boolean = false,
    val syncSharedOffered: Boolean = false,
)

sealed interface FilesyncSettingsUiAction {
    data class SetIconVisible(val visible: Boolean) : FilesyncSettingsUiAction
    data class SetSyncSharedOffered(val offered: Boolean) : FilesyncSettingsUiAction
}
