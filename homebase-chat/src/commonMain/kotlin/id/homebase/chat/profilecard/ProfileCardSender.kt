package id.homebase.chat.profilecard

import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.util.compareStringUuId
import id.homebase.api.file.contentTypeFromBytes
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
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.core.contacts.ConnectionService
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlin.uuid.Uuid

interface CardSending {
    fun recipients(circleId: String?, self: String): Flow<CardRecipients?>

    /** Runs in the app's scope, so [report] hears how it ended after the card is left. */
    fun send(recipients: List<RecipientModel>, png: ByteArray, circleId: String?, report: (CardSendOutcome) -> Unit)
}

class ProfileCardSender(
    private val chatRecipients: ChatRecipients,
    private val connectionService: ConnectionService,
    private val connectionProvider: ConnectionNetworkProvider,
    private val sender: ChatMessageSenderService,
    private val conversationService: ConversationService,
    private val conversationStream: ConversationStream,
    private val fileOperationsProvider: FileOperationsProvider,
    /** The app's: a send the person started finishes even if they leave the card. */
    private val scope: CoroutineScope,
) : CardSending {
    /** Who the card may go to: anyone for the public card ([circleId] null), else only that circle; null while read. */
    override fun recipients(circleId: String?, self: String): Flow<CardRecipients?> = flow {
        // Circles never loaded get one read; if it fails too, the picker says so rather than spinning.
        if (circleId != null && !connectionService.circles.value.isLoaded) connectionService.refresh()
        emitAll(
            combine(chatRecipients.groups(RecipientOrder.RecentChats), connectionService.circles) { groups, circles ->
                when {
                    groups == null -> null
                    circleId == null -> CardRecipients.Listed(groups)
                    !circles.isLoaded -> CardRecipients.CircleUnavailable
                    else -> CardRecipients.Listed(groups.withinCircle(circles.membersOf(circleId), self))
                }
            },
        )
    }.flowOn(Dispatchers.Default)

    override fun send(recipients: List<RecipientModel>, png: ByteArray, circleId: String?, report: (CardSendOutcome) -> Unit) {
        scope.launch {
            var outcome: CardSendOutcome? = null
            // In finally, as a stray CancellationException would otherwise leave the card waiting on a report forever.
            try {
                outcome = attempt { sendNow(recipients, png, circleId) }
            } finally {
                report(outcome ?: CardSendOutcome(sent = 0, failed = recipients.size))
            }
        }
    }

    /** Once per chat, however many of [recipients] stand for it; one chat failing doesn't stop the rest. */
    private suspend fun sendNow(recipients: List<RecipientModel>, png: ByteArray, circleId: String?): CardSendOutcome {
        val path = fileOperationsProvider.writeBytesToTempFile(bytes = png, prefix = "profile-card", suffix = ".png")
        var failed = 0
        try {
            // Read fresh, not from the cache: a person taken out of the circle must not get its card.
            val members = circleId?.let { id ->
                attempt { connectionProvider.getCirclesWithMembers() }
                    ?.firstOrNull { compareStringUuId(it.circle.id, id) }
                    ?.members?.mapTo(HashSet()) { it.domainName.lowercase() }
                    ?: return CardSendOutcome(sent = 0, failed = recipients.size)
            }
            // Before its chat is resolved: resolving a contact's creates a chat with them.
            val allowed = recipients.filter { members == null || it !is RecipientModel.Contact || it.contact.odinId.domainName.lowercase() in members }
            failed += recipients.size - allowed.size
            val chats = allowed.mapNotNull { recipient ->
                attempt { conversationService.conversationIdFor(recipient) }.also { if (it == null) failed++ }
            }.distinct().filter { chat ->
                // Checked again here against whom the send will reach: the picker's list can be stale.
                (members == null || reachesOnlyCircle(chat, members)).also { if (!it) failed++ }
            }
            // A bundle each: the outbox consumes a built bundle's files once its message is sent.
            val sent = chats.count { chat ->
                attempt {
                    sender.sendNewTypedMessage(
                        messageUniqueId = Uuid.random(),
                        conversationId = chat,
                        content = MessageContent.ProfileCard(ProfileCardDescriptor(circleId = circleId)),
                        previousMessageUniqueId = null,
                        payloadBundle = MessageAttachmentBuilder.buildSingle(
                            attachment = AttachmentInput(filePath = path, contentType = contentTypeFromBytes(png)),
                            fileOperationsProvider = fileOperationsProvider,
                            payloadKey = ChatProtocol.PAYLOAD_KEY_MESSAGE_WEB + "0",
                        ),
                    )
                } != null
            }
            return CardSendOutcome(sent = sent, failed = failed + chats.size - sent)
        } finally {
            // Each send has encrypted its own copy by the time it returns.
            fileOperationsProvider.deleteTempFile(path)
        }
    }

    private suspend fun reachesOnlyCircle(chat: Uuid, members: Set<String>): Boolean {
        if (chat == ChatProtocol.ConversationWithYourselfId) return true
        val reached = attempt { conversationStream.getRecipients(chat, emptyList(), null) }.orEmpty()
        return reached.isNotEmpty() && reached.all { it.domainName.lowercase() in members }
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(tag = "ProfileCardSender", throwable = e) { "card not sent to a chat" }
        null
    }
}

data class CardSendOutcome(val sent: Int, val failed: Int)

sealed interface CardRecipients {
    data class Listed(val groups: List<RecipientGroupModel>) : CardRecipients

    /** A circle card's members couldn't be read (offline, nothing cached), so no chat can be checked against them. */
    data object CircleUnavailable : CardRecipients
}

fun List<RecipientGroupModel>.withinCircle(members: Set<String>, self: String): List<RecipientGroupModel> {
    val me = self.lowercase()
    fun inCircle(identity: String) = identity.lowercase().let { it in members || it == me }
    return mapNotNull { group ->
        val kept = group.recipients.filter { recipient ->
            when (recipient) {
                is RecipientModel.Contact -> inCircle(recipient.contact.odinId.domainName)
                // A chat whose members haven't loaded yet would pass vacuously, then send to whoever they turn out to be.
                is RecipientModel.Conversation -> recipient.conversation.conversation.let { chat ->
                    (chat.isWithSelf || chat.participants.any { it.domainName.lowercase() != me }) && chat.participants.all { inCircle(it.domainName) }
                }
            }
        }
        if (kept.isEmpty()) null else group.copy(recipients = kept)
    }
}
