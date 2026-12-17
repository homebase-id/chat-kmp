package id.homebase.core.ui.screens.moments

import id.homebase.api.image.SendQuality
import id.homebase.core.settings.SendQualityApp

data class MomentsSettingsUiState(
    val iconVisible: Boolean = false,
    val quality: SendQuality = SendQualityApp.Moments.default,
    val autoSaveIncomingMedia: Boolean = false,
    /** False on the web, whose album only takes what a person saves. */
    val savesInBackground: Boolean = true,
)

sealed interface MomentsSettingsUiAction {
    data class SetIconVisible(val visible: Boolean) : MomentsSettingsUiAction
    data class SetQuality(val quality: SendQuality) : MomentsSettingsUiAction
    data class SetAutoSaveIncomingMedia(val enabled: Boolean) : MomentsSettingsUiAction
}
