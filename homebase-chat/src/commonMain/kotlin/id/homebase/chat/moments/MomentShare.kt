package id.homebase.chat.moments

import id.homebase.api.common.OdinId
import id.homebase.api.image.SendQuality
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import kotlin.uuid.Uuid

/** The attachment editor's Moment toggle; on, [quality] is this send's quality and the chat setting stays as it is. */
data class MomentToggle(val quality: SendQuality? = null) {
    val on: Boolean get() = quality != null

    /** On starts from [momentSetting], the Moments app's own send quality. */
    fun toggled(momentSetting: SendQuality): MomentToggle = MomentToggle(if (on) null else momentSetting)

    fun qualityFor(chatSetting: SendQuality): SendQuality = quality ?: chatSetting
}

/** Only photos and videos, never a sticker, can be shared as a moment. */
internal fun canShareAsMoment(attachments: List<AttachmentPendingFile>): Boolean =
    attachments.isNotEmpty() && attachments.all {
        when (it) {
            is AttachmentPendingFile.FileImage -> !it.forceSticker
            is AttachmentPendingFile.Gallery -> !it.forceSticker
            is AttachmentPendingFile.FileVideo -> true
            is AttachmentPendingFile.File, is AttachmentPendingFile.Audio -> false
        }
    }

/** A mark of [target]'s [payloadKeys] (null: all its photos and videos). */
data class MomentPointer(val target: MessageUiModel, val payloadKeys: List<String>?)

/** [share]: the picked items' indices that go in the shared moment; [marks]: those already in the chat from someone else. */
data class MomentSharePlan(val share: List<Int>, val marks: List<MomentPointer>)

private data class Owner(val message: MessageUiModel, val key: String)

/**
 * Splits the picked items by their source [hashes] (null: unread): those whose hash a photo or video of one [loaded]
 * message from someone else carries become a mark of it, per [planMomentMark]; the rest are shared, and so are
 * matches while [moments] aren't read yet.
 */
internal fun planMomentShare(
    hashes: List<Uuid?>,
    loaded: List<MessageUiModel>,
    moments: ConversationMoments?,
    self: OdinId?,
): MomentSharePlan {
    val owners = HashMap<Uuid, Owner>()
    loaded
        .filter {
            !it.isDeleted && it.isOnServer && !it.isFromActiveUser(self) &&
                it.dataType != ChatProtocol.ChatMomentMessageDataType
        }
        .sortedBy { it.created }
        .forEach { message ->
            val messageHashes = message.sourceHashes()
            message.momentMedia().forEach { payload ->
                messageHashes[payload.key]?.let { owners.getOrPut(it) { Owner(message, payload.key) } }
            }
        }
    val share = mutableListOf<Int>()
    val picksByMessage = LinkedHashMap<Uuid, MutableList<IndexedValue<Owner>>>()
    hashes.forEachIndexed { index, hash ->
        val owner = hash?.let(owners::get)
        if (owner == null) share += index
        else picksByMessage.getOrPut(owner.message.id, ::mutableListOf) += IndexedValue(index, owner)
    }
    val marks = picksByMessage.values.mapNotNull { picks ->
        val target = picks.first().value.message
        val keys = picks.mapTo(LinkedHashSet()) { it.value.key }.toList()
        when (val plan = planMomentMark(target, keys, moments?.mediaKeys)) {
            MomentMarkPlan.NotLoaded -> null.also { share += picks.map { it.index } }
            MomentMarkPlan.AlreadyMoment -> null
            is MomentMarkPlan.Send -> MomentPointer(target, plan.payloadKeys)
        }
    }
    return MomentSharePlan(share.sorted(), marks)
}
