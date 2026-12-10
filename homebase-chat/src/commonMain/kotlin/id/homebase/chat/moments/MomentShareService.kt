package id.homebase.chat.moments

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.auth.synthesizeOwnerSession
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.file.FileOperationsProvider
import id.homebase.chat.conversationlist.RecipientGroupModel
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.conversationlist.recipientGroups
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.convo.ConversationEnricher
import id.homebase.chat.services.convo.ConversationService
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.core.contacts.ContactService
import id.homebase.core.settings.DeveloperPreferences
import id.homebase.core.settings.SendQualityApp
import id.homebase.core.settings.UserPreferences
import kotlinx.coroutines.flow.StateFlow
import kotlin.uuid.Uuid

/** "Share as moment" from Photos: the chats to pick from, and the send as one moment (ADDING_TYPED_MESSAGE_KIND.md, "Moment"). */
class MomentShareService(
    private val sender: ChatMessageSenderService,
    private val conversationService: ConversationService,
    private val conversationStream: ConversationStream,
    private val contactService: ContactService,
    private val ownerSessionRepository: OwnerSessionRepository,
    private val credentialsManager: CredentialsManager,
    private val userPreferences: UserPreferences,
    private val fileOperationsProvider: FileOperationsProvider,
    developerPreferences: DeveloperPreferences,
) {
    private val enricher = ConversationEnricher()

    val enabled: StateFlow<Boolean> = developerPreferences.momentsInChatEnabled

    /** The chats as the Forward sheet lists them, most recent first. */
    fun recipients(): List<RecipientGroupModel> {
        val session = synthesizeOwnerSession(ownerSessionRepository.user.value, credentialsManager.credentialsFlow.value) ?: return emptyList()
        val contacts = contactService.contacts.value
        val byId = contacts.associateBy { it.odinId }
        val chats = conversationStream.conversations.value.items
            .sortedByDescending { it.latestMessageTimestamp }
            .map { enricher.enrich(it, byId, session) }
        return recipientGroups(chats, contacts)
    }

    /** Shares [attachments] as one moment in [recipient]'s chat, at the Moments send quality; returns the chat. */
    suspend fun share(recipient: RecipientModel, description: String, attachments: List<AttachmentInput>): Uuid {
        val conversationId = when (recipient) {
            is RecipientModel.Contact -> conversationService.oneOnOneConversationId(recipient.contact.odinId)
            is RecipientModel.Conversation -> recipient.conversation.conversation.id
        }
        sender.shareMoment(
            messageId = Uuid.random(),
            conversationId = conversationId,
            description = description,
            attachments = attachments,
            sentAt = UnixTimeUtc.now(),
            fileOperationsProvider = fileOperationsProvider,
            quality = userPreferences.sendQuality(SendQualityApp.Moments),
        )
        return conversationId
    }
}

