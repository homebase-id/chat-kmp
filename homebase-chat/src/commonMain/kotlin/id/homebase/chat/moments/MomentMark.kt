package id.homebase.chat.moments

import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.content.MessageContent
import kotlin.uuid.Uuid

/** My sent mark of a message: [keys] it names (null: all its photos and videos), [held] those it keeps in the stream. */
data class MyMark(val id: Uuid, val keys: List<String>?, val held: Set<String>) {
    fun covers(key: String) = keys == null || key in keys
}

/** What the long-press menu needs to know about one conversation's moments. */
data class ConversationMoments(
    val conversationId: Uuid,
    /** [momentMediaKey] of every item in the stream, and of my marks still sending. */
    val mediaKeys: Set<Any> = emptySet(),
    /** My sent marks by the message they mark; a shared moment carries its photos, so it is never here. */
    val mine: Map<Uuid, List<MyMark>> = emptyMap(),
) {
    /** A mark still sending blocks a duplicate but isn't mine to remove yet. Null [keys]: the whole set. */
    fun withMark(target: MessageUiModel, keys: List<String>?): ConversationMoments {
        val hashes = target.sourceHashes()
        val marked = target.momentMedia().map { it.key }.filter { keys == null || it in keys }
        return copy(mediaKeys = mediaKeys + marked.map { momentMediaKey(hashes[it], target.id, it) })
    }
}

/**
 * Only sent marks are moments, and a mark of mine counts for the items it still holds once the stream drops
 * duplicates; my marks still sending count against a duplicate, so a quick second mark finds them.
 */
internal fun conversationMoments(
    conversationId: Uuid,
    moments: List<MessageUiModel>,
    targets: Map<Uuid, MessageUiModel>,
    self: OdinId?,
): ConversationMoments {
    val sent = moments.filter { !it.isPendingSend && !it.isFailedSend }
    val resolved = resolveMoments(sent, targets)
    val myMarks = sent.filter { it.isFromActiveUser(self) }.associateBy { it.id }
    val mine = resolved
        .filter { it.source.id != it.momentMessageId && it.momentMessageId in myMarks }
        .groupBy({ it.source.id }) { moment ->
            val keys = (myMarks.getValue(moment.momentMessageId).messageContent as? MessageContent.Moment)?.descriptor?.keys
            MyMark(moment.momentMessageId, keys, moment.payloads.mapTo(HashSet()) { it.key })
        }
    val stream = ConversationMoments(
        conversationId = conversationId,
        mediaKeys = resolved.flatMapTo(HashSet()) { moment ->
            moment.payloads.map { momentMediaKey(moment.sourceHashes[it.key], moment.source.id, it.key) }
        },
        mine = mine,
    )
    return moments
        .filter { it.isPendingSend && !it.isFailedSend && !it.isDeleted && it.isFromActiveUser(self) }
        .mapNotNull { (it.messageContent as? MessageContent.Moment)?.descriptor }
        .fold(stream) { acc, descriptor ->
            val target = descriptor.target?.let(targets::get) ?: return@fold acc
            acc.withMark(target, descriptor.keys)
        }
}

sealed interface MomentMenuEntry {
    data object Mark : MomentMenuEntry
    data object Remove : MomentMenuEntry
}

/** For the item long-pressed, else the whole set: Remove when my sent marks hold all of it. Null [myMarks]: not read yet. */
internal fun momentMenuEntry(
    message: MessageUiModel,
    momentsInChat: Boolean,
    myMarks: List<MyMark>?,
    busy: Boolean,
    pressedKey: String?,
): MomentMenuEntry? {
    if (!momentsInChat || myMarks == null || busy || message.isDeleted || message.isPendingSend || message.isFailedSend) return null
    if (message.dataType == ChatProtocol.ChatMomentMessageDataType) return null
    val media = message.momentMedia().map { it.key }
    if (media.isEmpty()) return null
    val keys = message.momentKeysFor(pressedKey) ?: media
    return if (keys.all { key -> myMarks.any { key in it.held } }) MomentMenuEntry.Remove else MomentMenuEntry.Mark
}

/** Null [remark]: nothing to send again. */
data class MomentUnmarkPlan(val delete: List<MyMark>, val remark: List<String>?)

/**
 * Taking [payloadKeys]' item (null: the whole set) of [target] out of my marks [myMarks]: the marks covering it go,
 * and the other items they covered, not still covered by a mark that stays, are marked again.
 */
internal fun planMomentUnmark(target: MessageUiModel, myMarks: List<MyMark>, payloadKeys: List<String>?): MomentUnmarkPlan {
    if (payloadKeys == null) return MomentUnmarkPlan(myMarks, null)
    val (delete, keep) = myMarks.partition { mark -> payloadKeys.any(mark::covers) }
    val remark = target.momentMedia().map { it.key }.filter { key ->
        key !in payloadKeys && delete.any { it.covers(key) } && keep.none { it.covers(key) }
    }
    return MomentUnmarkPlan(delete, remark.ifEmpty { null })
}

/** The item long-pressed in a multi-item message, else null for the whole set. */
internal fun MessageUiModel.momentKeysFor(pressedKey: String?): List<String>? {
    val media = momentMedia()
    return pressedKey?.takeIf { media.size > 1 && media.any { it.key == pressedKey } }?.let(::listOf)
}

sealed interface MomentMarkPlan {
    data object NotLoaded : MomentMarkPlan
    data object AlreadyMoment : MomentMarkPlan
    /** Null keys: the whole set. */
    data class Send(val payloadKeys: List<String>?) : MomentMarkPlan
}

/** Marks [requested] (null: all) of [target]'s media, leaving out what's already in the stream; null [mediaKeys]: not read yet. */
internal fun planMomentMark(target: MessageUiModel, requested: List<String>?, mediaKeys: Set<Any>?): MomentMarkPlan {
    if (mediaKeys == null) return MomentMarkPlan.NotLoaded
    val hashes = target.sourceHashes()
    val media = target.momentMedia().map { it.key }
    val fresh = (requested ?: media).filter { it in media && momentMediaKey(hashes[it], target.id, it) !in mediaKeys }
    return when {
        fresh.isEmpty() -> MomentMarkPlan.AlreadyMoment
        requested == null && fresh.size == media.size -> MomentMarkPlan.Send(null)
        else -> MomentMarkPlan.Send(fresh)
    }
}
