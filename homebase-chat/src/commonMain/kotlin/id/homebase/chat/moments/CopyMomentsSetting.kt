package id.homebase.chat.moments

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.services.convo.ConversationService
import id.homebase.core.settings.DeveloperPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** [show] follows whether a chat's settings show "Copy moments to Photos". */
internal fun ViewModel.followCopyMomentsShown(developerPreferences: DeveloperPreferences, show: (Boolean) -> Unit) {
    viewModelScope.launch { developerPreferences.momentsInChatEnabled.collect(show) }
}

/** Shows [on] through [show] at once, and the old value again when it can't be saved. */
internal fun ViewModel.setCopyMoments(conversationService: ConversationService, conversation: ConversationUiModel?, on: Boolean, show: (Boolean) -> Unit) {
    conversation ?: return
    show(on)
    viewModelScope.launch {
        try {
            conversationService.setCopiesMomentsToPhotos(conversation.id, on)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Failed to save the moment copy setting", e)
            show(!on)
        }
    }
}
