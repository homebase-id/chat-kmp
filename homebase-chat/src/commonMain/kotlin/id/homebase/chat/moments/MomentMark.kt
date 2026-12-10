package id.homebase.chat.moments

import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import kotlin.uuid.Uuid

/** My sent mark of a message: [keys] it names (null: all its photos and videos), [held] those it shows in the stream. */
data class MyMark(val id: Uuid, val keys: List<String>?, val held: Set<String>) {
    fun covers(key: String) = keys.covers(key)
}

/** [keys] are what honoured retractions left it. */
data class OtherMark(val id: Uuid, val keys: List<String>?, val hidden: Boolean) {
    fun covers(key: String) = keys.covers(key)
}

/** What the long-press menu needs to know about one conversation's moments. */
data class ConversationMoments(
    val conversationId: Uuid,
    /** [momentMediaKey] of every item in the stream, and of my marks still sending. */
    val mediaKeys: Set<Any> = emptySet(),
    /** My sent marks by the message they mark; a shared moment carries its photos, so it is never here. */
    val mine: Map<Uuid, List<MyMark>> = emptyMap(),
    /** The [mediaKeys] my own moments hold, shared or marked, my marks still sending included. */
    val myMediaKeys: Set<Any> = emptySet(),
    /** By source hash, the payload someone else's moment shows for it. */
    val othersMedia: Map<Uuid, PayloadDescriptor> = emptyMap(),
    /** Everyone else's sent marks by the message they mark; one honoured retractions took all of is not here. */
    val others: Map<Uuid, List<OtherMark>> = emptyMap(),
) {
    /** My shared moment's [sourceHashes], held at once so a quick second share finds them. */
    fun withShared(sourceHashes: Collection<Uuid>): ConversationMoments =
        copy(mediaKeys = mediaKeys + sourceHashes, myMediaKeys = myMediaKeys + sourceHashes)

    /** A mark still sending blocks a duplicate but isn't mine to remove yet. Null [keys]: the whole set. */
    fun withMark(target: MessageUiModel, keys: List<String>?): ConversationMoments {
        val hashes = target.sourceHashes()
        val marked = target.momentMedia().map { it.key }.filter { keys == null || it in keys }
            .map { momentMediaKey(hashes[it], target.id, it) }
        return copy(mediaKeys = mediaKeys + marked, myMediaKeys = myMediaKeys + marked)
    }
}

/**
 * Only sent marks are moments; a mark of mine shows ([MyMark.held]) the items it still holds once the stream drops
 * duplicates. My marks still sending count against a duplicate, so a quick second mark finds them.
 */
internal fun conversationMoments(
    conversationId: Uuid,
    moments: List<MessageUiModel>,
    targets: Map<Uuid, MessageUiModel>,
    self: OdinId?,
): ConversationMoments {
    val sent = moments.filter { it.isOnServer }
    val retracted = retractionsIn(sent, targets, self)
    val resolved = resolveMoments(sent, targets, retracted)
    // My retractions still sending already take their marks, so Remove isn't offered, nor sent, twice.
    val byId = moments.associateBy { it.id }
    val retracting = honouredRetractions(moments, { byId[it] ?: targets[it] }, self, countMyUnsent = true)
    val others = sent
        .filter { !it.isDeleted && !it.isFromActiveUser(self) }
        .mapNotNull { moment ->
            val descriptor = moment.momentDescriptor() ?: return@mapNotNull null
            val target = descriptor.target ?: return@mapNotNull null
            val named = descriptor.keys
            val keys = if (moment.id !in retracting) named else {
                val all = named ?: targets[target]?.momentMedia()?.map { it.key } ?: return@mapNotNull null
                all.filterNot { retracting.takes(moment.id, it) }.ifEmpty { return@mapNotNull null }
            }
            target to OtherMark(moment.id, keys, moment.isMomentHidden)
        }
        .groupBy({ it.first }, { it.second })
    val held = resolved.associate { moment -> moment.momentMessageId to moment.payloads.mapTo(HashSet()) { it.key } }
    val mine = sent
        .filter { !it.isDeleted && it.isFromActiveUser(self) }
        .mapNotNull { moment ->
            val descriptor = moment.momentDescriptor() ?: return@mapNotNull null
            val target = descriptor.target ?: return@mapNotNull null
            target to MyMark(moment.id, descriptor.keys, held[moment.id].orEmpty())
        }
        .groupBy({ it.first }, { it.second })
    fun ChatMoment.mediaKeys() = payloads.map { momentMediaKey(sourceHashes[it.key], source.id, it.key) }
    val stream = ConversationMoments(
        conversationId = conversationId,
        mediaKeys = resolved.flatMapTo(HashSet()) { it.mediaKeys() },
        mine = mine,
        myMediaKeys = resolved.filter { it.isMine(self) }.flatMapTo(HashSet()) { it.mediaKeys() },
        othersMedia = resolved.filterNot { it.isMine(self) }
            .flatMap { moment -> moment.payloads.mapNotNull { p -> moment.sourceHashes[p.key]?.let { it to p } } }
            .toMap(),
        others = others,
    )
    return moments
        .filter { !it.isOnServer && it.isPendingSend && !it.isDeleted && it.isFromActiveUser(self) }
        .mapNotNull { it.momentDescriptor() }
        .fold(stream) { acc, descriptor ->
            if (descriptor.target == null) return@fold acc.withShared(descriptor.sourceHashes.values)
            val target = targets[descriptor.target] ?: return@fold acc
            acc.withMark(target, descriptor.keys)
        }
}

private fun ChatMoment.isMine(self: OdinId?) = sharedBy == null || sharedBy == self

sealed interface MomentMenuEntry {
    data object Mark : MomentMenuEntry
    data object Remove : MomentMenuEntry
    data object Hide : MomentMenuEntry
}

/** For the item long-pressed, else the whole set; ADDING_TYPED_MESSAGE_KIND.md has the rules. Null [myMarks]: not read yet. */
internal fun momentMenuEntry(
    message: MessageUiModel,
    momentsInChat: Boolean,
    myMarks: List<MyMark>?,
    busy: Boolean,
    pressedKey: String?,
    othersMarks: List<OtherMark> = emptyList(),
    self: OdinId? = null,
): MomentMenuEntry? {
    if (!momentsInChat || myMarks == null || busy || message.isDeleted || !message.isOnServer) return null
    if (message.dataType == ChatProtocol.ChatMomentMessageDataType) return null
    val media = message.momentMedia().map { it.key }
    if (media.isEmpty()) return null
    val keys = message.momentKeysFor(pressedKey) ?: media
    fun held(key: String) = myMarks.any { key in it.held }
    val covered = keys.all { key -> held(key) || othersMarks.any { it.covers(key) } }
    return when {
        keys.any(::held) -> MomentMenuEntry.Remove
        !covered -> MomentMenuEntry.Mark
        message.isPostedBy(self) -> MomentMenuEntry.Remove
        keys.any { key -> othersMarks.any { !it.hidden && it.covers(key) } } -> MomentMenuEntry.Hide
        // Already a moment, only in marks I hid; there's no unhide yet.
        else -> null
    }
}

data class MomentRetraction(val markId: Uuid, val keys: List<String>?)

/** The owner taking [payloadKeys]' item (null: the whole set) out of each of [othersMarks] naming it. */
internal fun planMomentRetractions(othersMarks: List<OtherMark>, payloadKeys: List<String>?): List<MomentRetraction> {
    if (payloadKeys == null) return othersMarks.map { MomentRetraction(it.id, null) }
    return othersMarks.mapNotNull { mark ->
        val keys = payloadKeys.filter(mark::covers).ifEmpty { return@mapNotNull null }
        MomentRetraction(mark.id, keys.takeUnless { mark.keys != null && mark.keys.all { it in keys } })
    }
}

// A mark is one moment, so it is hidden whole.
internal fun planMomentHide(othersMarks: List<OtherMark>, payloadKeys: List<String>?): List<Uuid> =
    othersMarks.filter { mark -> !mark.hidden && (payloadKeys == null || payloadKeys.any(mark::covers)) }.map { it.id }

sealed interface MarkChange {
    val markId: Uuid
    data class Delete(override val markId: Uuid) : MarkChange
    /** The mark narrowed to [keys]. */
    data class Edit(override val markId: Uuid, val keys: List<String>) : MarkChange
}

/**
 * Taking [payloadKeys]' item (null: the whole set) of [target] out of my marks [myMarks]: each mark covering it
 * is edited to name its other items, or deleted when it named no other.
 */
internal fun planMomentUnmark(target: MessageUiModel, myMarks: List<MyMark>, payloadKeys: List<String>?): List<MarkChange> {
    if (payloadKeys == null) return myMarks.map { MarkChange.Delete(it.id) }
    val media = target.momentMedia().map { it.key }
    return myMarks.filter { mark -> payloadKeys.any(mark::covers) }.map { mark ->
        val rest = (mark.keys ?: media).filter { it !in payloadKeys }
        if (rest.isEmpty()) MarkChange.Delete(mark.id) else MarkChange.Edit(mark.id, rest)
    }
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

/** A mark points at an earlier message; a shared moment carries its own photos. */
val ChatMoment.isMarked: Boolean get() = source.id != momentMessageId

/** Where "Show in chat" lands: the marked message, or a shared moment's status line. */
val ChatMoment.shownInChatAt: Uuid get() = source.id

/** What the viewer's detail menu does with a moment. */
enum class MomentViewerRemoval(val forEveryone: Boolean) {
    /** My shared moment, edited to `retracted`. */
    RetractShare(true),
    /** My mark, deleted. */
    DeleteMark(true),
    /** Someone else's mark of my photo, retracted whole. */
    RetractMark(true),
    /** Anyone else's moment, hidden on my devices. */
    Hide(false),
}

fun ChatMoment.viewerRemoval(self: OdinId?): MomentViewerRemoval = when {
    message.isPostedBy(self) -> if (isMarked) MomentViewerRemoval.DeleteMark else MomentViewerRemoval.RetractShare
    isMarked && source.isPostedBy(self) -> MomentViewerRemoval.RetractMark
    else -> MomentViewerRemoval.Hide
}
