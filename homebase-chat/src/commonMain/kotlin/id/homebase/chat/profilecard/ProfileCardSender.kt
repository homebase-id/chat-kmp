package id.homebase.chat.profilecard

import id.homebase.api.file.FileOperationsProvider
import id.homebase.chat.conversationlist.ChatRecipients
import id.homebase.chat.conversationlist.RecipientGroupModel
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.conversationlist.RecipientOrder
import id.homebase.chat.conversationlist.conversationIdFor
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.builder.MessageAttachmentBuilder
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.convo.ConversationService
import id.homebase.core.contacts.ConnectionService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlin.uuid.Uuid

/** Sends the owner's profile card into chats (ADDING_TYPED_MESSAGE_KIND.md, "ProfileCard"). */
class ProfileCardSender(
    private val chatRecipients: ChatRecipients,
    private val connectionService: ConnectionService,
    private val sender: ChatMessageSenderService,
    private val conversationService: ConversationService,
    private val fileOperationsProvider: FileOperationsProvider,
) {
    /** Who the card may go to: anyone for the public card ([circleId] null), else only that circle; null while read. */
    fun recipients(circleId: String?, self: String): Flow<List<RecipientGroupModel>?> =
        combine(chatRecipients.groups(RecipientOrder.RecentChats), connectionService.circles) { groups, circles ->
            when {
                groups == null -> null
                circleId == null -> groups
                !circles.isLoaded -> null
                else -> groups.withinCircle(circles.membersOf(circleId), self)
            }
        }

    /** One message per recipient, each with [png] as its picture. */
    suspend fun send(recipients: List<RecipientModel>, png: ByteArray) {
        val path = fileOperationsProvider.writeBytesToTempFile(bytes = png, prefix = "profile-card", suffix = ".png")
        try {
            recipients.forEach { recipient ->
                sender.sendNewTypedMessage(
                    messageUniqueId = Uuid.random(),
                    conversationId = conversationService.conversationIdFor(recipient),
                    content = MessageContent.ProfileCard(ProfileCardDescriptor()),
                    previousMessageUniqueId = null,
                    payloadBundle = MessageAttachmentBuilder.buildSingle(
                        attachment = AttachmentInput(filePath = path, contentType = "image/png"),
                        fileOperationsProvider = fileOperationsProvider,
                        payloadKey = ChatProtocol.PAYLOAD_KEY_MESSAGE_WEB + "0",
                    ),
                )
            }
        } finally {
            // Each send has encrypted its own copy by the time it returns.
            fileOperationsProvider.deleteTempFile(path)
        }
    }
}

/** A circle card reaches only that circle: its members' contacts and 1:1 chats, and groups whose every member is one. */
fun List<RecipientGroupModel>.withinCircle(members: Set<String>, self: String): List<RecipientGroupModel> {
    fun inCircle(identity: String) = identity.lowercase().let { it in members || it == self.lowercase() }
    return mapNotNull { group ->
        val kept = group.recipients.filter { recipient ->
            when (recipient) {
                is RecipientModel.Contact -> inCircle(recipient.contact.odinId.domainName)
                is RecipientModel.Conversation -> recipient.conversation.conversation.participants.all { inCircle(it.domainName) }
            }
        }
        if (kept.isEmpty()) null else group.copy(recipients = kept)
    }
}
