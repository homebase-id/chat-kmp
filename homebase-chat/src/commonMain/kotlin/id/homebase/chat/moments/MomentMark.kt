package id.homebase.chat.moments

import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.content.MessageContent
import kotlin.uuid.Uuid

/** What the long-press menu needs to know about a conversation's moments. */
data class ConversationMoments(
    /** [momentMediaKey] of every item in the stream. */
    val mediaKeys: Set<Any> = emptySet(),
    /** My moment messages by the message holding their media: my marks of it, or my own shared moment. */
    val mine: Map<Uuid, List<Uuid>> = emptyMap(),
)

internal fun conversationMoments(
    moments: List<MessageUiModel>,
    resolved: List<ChatMoment>,
    self: OdinId?,
): ConversationMoments = ConversationMoments(
    mediaKeys = resolved.flatMapTo(HashSet()) { moment ->
        moment.payloads.map { momentMediaKey(moment.sourceHashes[it.key], moment.source.id, it.key) }
    },
    mine = moments
        .filter { !it.isDeleted && it.isFromActiveUser(self) }
        .mapNotNull { moment ->
            val descriptor = (moment.messageContent as? MessageContent.Moment)?.descriptor ?: return@mapNotNull null
            (descriptor.target ?: moment.id) to moment.id
        }
        .groupBy({ it.first }, { it.second }),
)

sealed interface MomentMenuEntry {
    data object Mark : MomentMenuEntry
    data class Remove(val momentMessageIds: List<Uuid>) : MomentMenuEntry
}

/** [myMoments] is [ConversationMoments.mine] for [message]. */
internal fun momentMenuEntry(
    message: MessageUiModel,
    momentsInChat: Boolean,
    myMoments: List<Uuid>?,
    busy: Boolean,
): MomentMenuEntry? {
    if (!momentsInChat || busy || message.isDeleted || message.isPendingSend || message.isFailedSend) return null
    if (!myMoments.isNullOrEmpty()) return MomentMenuEntry.Remove(myMoments)
    if (message.dataType == ChatProtocol.ChatMomentMessageDataType) return null
    return MomentMenuEntry.Mark.takeIf { message.momentMedia().isNotEmpty() }
}

/** The item long-pressed in a multi-item message, else null for the whole set. */
internal fun MessageUiModel.momentKeysFor(pressedKey: String?): List<String>? {
    val media = momentMedia()
    return pressedKey?.takeIf { media.size > 1 && media.any { it.key == pressedKey } }?.let(::listOf)
}

sealed interface MomentMarkPlan {
    data object AlreadyMoment : MomentMarkPlan
    /** Null keys: the whole set. */
    data class Send(val payloadKeys: List<String>?) : MomentMarkPlan
}

/** Marks [requested] (null: all) of [target]'s media, leaving out what's already in the stream. */
internal fun planMomentMark(target: MessageUiModel, requested: List<String>?, mediaKeys: Set<Any>): MomentMarkPlan {
    val hashes = target.sourceHashes()
    val media = target.momentMedia().map { it.key }
    val fresh = (requested ?: media).filter { it in media && momentMediaKey(hashes[it], target.id, it) !in mediaKeys }
    return when {
        fresh.isEmpty() -> MomentMarkPlan.AlreadyMoment
        requested == null && fresh.size == media.size -> MomentMarkPlan.Send(null)
        else -> MomentMarkPlan.Send(fresh)
    }
}
