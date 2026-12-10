package id.homebase.core.ui.screens.moments

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.chat.moments.MomentStream
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.core.moments.services.ChatMomentsSource
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlin.uuid.Uuid

/** Holds one chat's [ChatMomentsSource] for a viewer screen, and the chat's name for its header. */
class ChatMomentsViewModel(
    conversationId: Uuid,
    momentStream: MomentStream,
    actions: ChatMessageActionService,
    sender: ChatMessageSenderService,
    credentialsManager: CredentialsManager,
    conversationStream: ConversationStream,
) : ViewModel() {
    val source = ChatMomentsSource(conversationId, momentStream, actions, sender, credentialsManager, viewModelScope)

    val chatName: StateFlow<String?> = conversationStream.conversations
        .map { data -> data.items.firstOrNull { it.id == conversationId }?.getDisplayName()?.ifBlank { null } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}
