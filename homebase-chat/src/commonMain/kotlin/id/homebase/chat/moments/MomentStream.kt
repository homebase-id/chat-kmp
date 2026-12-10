package id.homebase.chat.moments

import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import co.touchlab.kermit.Logger
import id.homebase.chat.services.ChatMessageStream
import id.homebase.chat.services.ChatMessagesData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformLatest
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.convo.ConversationParticipantLookup
import id.homebase.chat.widget.replyQuoteConversationMediaPayloads
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** One moment in a conversation's stream, resolved to the media it shows. */
data class ChatMoment(
    val momentMessageId: Uuid,
    val sharedBy: OdinId?,
    val sharedAt: Instant,
    val description: String?,
    /** The message holding the media: the moment itself, or the message it marks. */
    val source: MessageUiModel,
    val payloads: List<PayloadDescriptor>,
    val sourceHashes: Map<String, Uuid>,
)

/** Every moment in a conversation, read from the local database. */
@OptIn(ExperimentalCoroutinesApi::class)
class MomentStream(
    private val chatMessageStream: ChatMessageStream,
    private val conversations: ConversationParticipantLookup,
) {

    /** Newest first; see [resolveMoments]. */
    suspend fun momentsIn(conversationId: Uuid): List<ChatMoment> {
        val (moments, targets) = load(conversationId)
        return resolveMoments(moments, targets)
    }

    /**
     * Reread when the chat database changes for the conversation (a batch for it, a finished sync, an upload
     * ending) and when a moment in its loaded window changes; a failed read is logged and skipped.
     */
    fun conversationMomentsFlow(conversationId: Uuid, self: OdinId?): Flow<ConversationMoments> {
        val window = chatMessageStream.observeMessages(conversationId)
            .filterIsInstance<ChatMessagesData.Messages>()
            .map { data ->
                data.window.messages
                    .filter { it.dataType == ChatProtocol.ChatMomentMessageDataType }
                    .map { WindowMoment(it.id, it.isDeleted, it.isPendingSend, it.isFailedSend) }
            }
            .distinctUntilChanged()
        return merge(window.map { }, chatMessageStream.databaseChanges(conversationId))
            .transformLatest {
                try {
                    emit(conversationMoments(conversationId, self))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(tag = "MomentStream", throwable = e) { "Couldn't read the moments of $conversationId" }
                }
            }
    }

    suspend fun message(id: Uuid): MessageUiModel? = chatMessageStream.getMessage(id)

    suspend fun conversationMoments(conversationId: Uuid, self: OdinId?): ConversationMoments {
        val (moments, targets) = load(conversationId)
        return conversationMoments(conversationId, moments, targets, self)
    }

    private suspend fun load(conversationId: Uuid): Pair<List<MessageUiModel>, Map<Uuid, MessageUiModel>> {
        val moments = mutableListOf<MessageUiModel>()
        var cursor: QueryBatchCursor? = null
        do {
            val page = chatMessageStream.fetchMessages(
                conversationId = conversationId,
                cursor = cursor,
                datatypesAnyOf = listOf(ChatProtocol.ChatMomentMessageDataType),
            )
            moments += page.records
            cursor = page.cursor
        } while (page.hasMoreRows)

        val targetIds = moments.mapNotNull { (it.messageContent as? MessageContent.Moment)?.descriptor?.target }.distinct()
        val targets = targetIds.chunked(TARGET_CHUNK)
            .flatMap { chatMessageStream.getMessages(it, conversationId).records }
            .associateBy { it.id }
        val exitedAt = conversations.getConversationById(conversationId)?.exitedAt
        return moments.filterNot { it.isHiddenByExit(exitedAt) } to targets.filterValues { !it.isHiddenByExit(exitedAt) }
    }

    private data class WindowMoment(val id: Uuid, val isDeleted: Boolean, val isPendingSend: Boolean, val isFailedSend: Boolean)

    private companion object {
        const val TARGET_CHUNK = 500
    }
}

/**
 * [moments] resolved against [targets] (marked messages by id), newest first by the server's
 * [MessageUiModel.created], which the sender can't set. A moment that's deleted, doesn't parse, or marks a
 * message that's missing, deleted or without the chosen media is left out. A source hash appears once (a payload
 * without one, once per message): a later moment loses what an earlier one holds, and goes if nothing remains.
 * The source's own hashes win over a marker's copies, so nobody can re-hash another's photo.
 */
internal fun resolveMoments(moments: List<MessageUiModel>, targets: Map<Uuid, MessageUiModel>): List<ChatMoment> {
    val candidates = moments.sortedBy { it.created }.mapNotNull { moment ->
        if (moment.isDeleted) return@mapNotNull null
        val descriptor = (moment.messageContent as? MessageContent.Moment)?.descriptor ?: return@mapNotNull null
        val source = if (descriptor.target == null) moment else {
            targets[descriptor.target]?.takeUnless { it.isDeleted } ?: return@mapNotNull null
        }
        val payloads = source.momentMedia().filter { descriptor.keys == null || it.key in descriptor.keys }
        ChatMoment(
            momentMessageId = moment.id,
            sharedBy = moment.originalAuthor,
            sharedAt = moment.userDate,
            description = descriptor.description,
            source = source,
            payloads = payloads,
            sourceHashes = descriptor.sourceHashes + source.sourceHashes(),
        )
    }
    val sharedIds = candidates.filter { it.source.id == it.momentMessageId }.map { it.momentMessageId }.toSet()
    // A mark of a moment message comes after it, whatever the servers' times: the share keeps its photos.
    val kept = candidates.flatMap { moment -> moment.payloads.map { moment to it } }
        .sortedBy { (moment, _) -> moment.source.id != moment.momentMessageId && moment.source.id in sharedIds }
        .distinctBy { (moment, payload) -> momentMediaKey(moment.sourceHashes[payload.key], moment.source.id, payload.key) }
        .groupBy({ it.first.momentMessageId }, { it.second })
    return candidates.mapNotNull { moment ->
        val payloads = kept[moment.momentMessageId] ?: return@mapNotNull null
        moment.copy(
            payloads = payloads,
            sourceHashes = payloads.mapNotNull { p -> moment.sourceHashes[p.key]?.let { p.key to it } }.toMap(),
        )
    }.reversed()
}

/** What makes two moments' items the same picture: its source hash, else the payload itself. */
fun momentMediaKey(sourceHash: Uuid?, sourceMessageId: Uuid, payloadKey: String): Any =
    sourceHash ?: (sourceMessageId to payloadKey)

// A typed kind's images are its own art (an event cover, a location map), not photos shared into the chat.
internal fun MessageUiModel.momentMedia(): List<PayloadDescriptor> =
    if (messageContent != null && messageContent !is MessageContent.Moment) emptyList()
    else replyQuoteConversationMediaPayloads().filter {
        it.key != ChatProtocol.PAYLOAD_KEY_LOCATION && it.isVisualMedia() && it.imageFile()?.isSticker != true
    }

/** A moment message's own hashes ride in its descriptor. */
internal fun MessageUiModel.sourceHashes(): Map<String, Uuid> =
    (messageContent as? MessageContent.Moment)?.descriptor?.sourceHashes ?: messageAppData.sourceHashes
