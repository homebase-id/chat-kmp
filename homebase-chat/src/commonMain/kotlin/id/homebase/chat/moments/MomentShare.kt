package id.homebase.chat.moments

import id.homebase.api.common.OdinId
import id.homebase.api.image.MediaQuality
import id.homebase.api.image.SendQuality
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import kotlin.uuid.Uuid

/** The attachment editor's Moment toggle; on, [quality] is this send's quality and the setting stays as it is. */
data class MomentToggle(val quality: SendQuality? = null) {
    val on: Boolean get() = quality != null

    fun toggled(setting: SendQuality): MomentToggle =
        if (on) MomentToggle() else MomentToggle(SendQuality(setting.photo.hdIfStandard(), setting.video.hdIfStandard()))

    fun withQuality(chosen: SendQuality): MomentToggle = if (on) MomentToggle(chosen) else this

    fun qualityFor(setting: SendQuality): SendQuality = quality ?: setting
}

private fun MediaQuality.hdIfStandard() = if (this == MediaQuality.STANDARD) MediaQuality.HD else this

/** A mark of [target]'s [payloadKeys] (null: all its photos and videos). */
data class MomentPointer(val target: MessageUiModel, val payloadKeys: List<String>?)

/** [share]: the picked items' indices that go in the shared moment; [marks]: those already in the chat from someone else. */
data class MomentSharePlan(val share: List<Int>, val marks: List<MomentPointer>)

/**
 * Splits the picked items by their source [hashes] (null: unread): one whose hash a photo or video of a [loaded]
 * message from someone else carries becomes a mark of it, or nothing when [streamKeys] already hold it; the rest
 * are shared.
 */
internal fun planMomentShare(
    hashes: List<Uuid?>,
    loaded: List<MessageUiModel>,
    streamKeys: Set<Any>,
    self: OdinId?,
): MomentSharePlan {
    val owners = HashMap<Uuid, Pair<MessageUiModel, String>>()
    loaded
        .filter {
            !it.isDeleted && it.isOnServer && !it.isFromActiveUser(self) &&
                it.dataType != ChatProtocol.ChatMomentMessageDataType
        }
        .sortedBy { it.created }
        .forEach { message ->
            val messageHashes = message.sourceHashes()
            message.momentMedia().forEach { payload ->
                messageHashes[payload.key]?.let { owners.getOrPut(it) { message to payload.key } }
            }
        }
    val share = mutableListOf<Int>()
    val marked = LinkedHashMap<Uuid, Pair<MessageUiModel, MutableList<String>>>()
    hashes.forEachIndexed { index, hash ->
        val owner = hash?.let(owners::get)
        when {
            owner == null -> share += index
            hash in streamKeys -> Unit
            else -> {
                val keys = marked.getOrPut(owner.first.id) { owner.first to mutableListOf() }.second
                if (owner.second !in keys) keys += owner.second
            }
        }
    }
    val marks = marked.values.map { (target, keys) ->
        MomentPointer(target, keys.takeUnless { it.size == target.momentMedia().size })
    }
    return MomentSharePlan(share, marks)
}
