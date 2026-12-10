package id.homebase.chat.moments

import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatMessageStream
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.content.MessageContent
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
class MomentStream(private val chatMessageStream: ChatMessageStream) {

    /** Newest first; see [resolveMoments]. */
    suspend fun momentsIn(conversationId: Uuid): List<ChatMoment> {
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
        return resolveMoments(moments, targets)
    }

    private companion object {
        const val TARGET_CHUNK = 500
    }
}

/**
 * [moments] resolved against [targets] (marked messages by id), newest first. A moment that's deleted, doesn't
 * parse, or marks a message that's missing, deleted or without the chosen media is left out. A source hash
 * appears once: a later moment loses the media an earlier one already holds, and is left out if nothing remains.
 */
internal fun resolveMoments(moments: List<MessageUiModel>, targets: Map<Uuid, MessageUiModel>): List<ChatMoment> {
    val seen = mutableSetOf<Uuid>()
    return moments.sortedBy { it.userDate }.mapNotNull { moment ->
        if (moment.isDeleted) return@mapNotNull null
        val descriptor = (moment.messageContent as? MessageContent.Moment)?.descriptor ?: return@mapNotNull null
        val source = if (descriptor.target == null) moment else {
            targets[descriptor.target]?.takeUnless { it.isDeleted || it.conversationId != moment.conversationId }
                ?: return@mapNotNull null
        }
        val hashes = source.messageAppData.sourceHashes + descriptor.sourceHashes
        val chosen = source.momentMedia().filter { descriptor.keys == null || it.key in descriptor.keys }
        val kept = chosen.filter { payload -> hashes[payload.key]?.let(seen::add) ?: true }
        if (kept.isEmpty()) return@mapNotNull null
        ChatMoment(
            momentMessageId = moment.id,
            sharedBy = moment.originalAuthor,
            sharedAt = moment.userDate,
            description = descriptor.description,
            source = source,
            payloads = kept,
            sourceHashes = hashes.filterKeys { key -> kept.any { it.key == key } },
        )
    }.reversed()
}

internal fun MessageUiModel.momentMedia(): List<PayloadDescriptor> =
    payloads.orEmpty().filter { it.key.startsWith(ChatProtocol.PAYLOAD_KEY_MESSAGE_WEB) && it.isVisualMedia() }

internal fun MessageUiModel.momentMediaKeys(): List<String> = momentMedia().map { it.key }
