package id.homebase.chat.conversationsettings

sealed interface ConversationSettingsUiAction {
    data object BackClicked : ConversationSettingsUiAction
    data class SetCopyMoments(val on: Boolean) : ConversationSettingsUiAction
}