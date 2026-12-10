package id.homebase.core.ui.screens.moments

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.chat.moments.MomentStream
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.convo.ConversationEnricher
import id.homebase.chat.services.convo.ConversationService
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.core.contacts.ContactService
import id.homebase.core.moments.services.ChatMomentsSource
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.stateIn
import kotlin.uuid.Uuid

/** Holds one chat's [ChatMomentsSource] for its viewer screens, and the chat for its header. */
class ChatMomentsViewModel(
    conversationId: Uuid,
    momentStream: MomentStream,
    actions: ChatMessageActionService,
    sender: ChatMessageSenderService,
    credentialsManager: CredentialsManager,
    conversationStream: ConversationStream,
    contactService: ContactService,
    ownerSessionRepository: OwnerSessionRepository,
    conversationService: ConversationService,
) : ViewModel() {
    val source = ChatMomentsSource(
        conversationId, momentStream, actions, sender, credentialsManager, viewModelScope, conversationService::markMomentsSeen,
    )

    private val enricher = ConversationEnricher()

    val chat: StateFlow<EnrichedConversationUiModel?> = combine(
        conversationStream.conversations,
        contactService.contacts,
        ownerSessionRepository.user.filterNotNull(),
    ) { conversations, contacts, session ->
        conversations.items.firstOrNull { it.id == conversationId }
            ?.let { enricher.enrich(it, contacts.associateBy { contact -> contact.odinId }, session) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}
