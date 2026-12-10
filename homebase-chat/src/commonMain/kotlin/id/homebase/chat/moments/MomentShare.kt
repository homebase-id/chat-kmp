package id.homebase.chat.moments

import id.homebase.api.client.drives.files.DescriptorContent
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.api.image.ImageSize
import id.homebase.api.image.SendQuality
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.chat.conversationlist.sendContentType
import id.homebase.chat.conversationlist.sendsAsSticker
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.builder.isPhotoOrVideo
import kotlin.math.abs
import kotlin.uuid.Uuid

/** The attachment editor's Moment toggle; on, [quality] is this send's quality and the chat setting stays as it is. */
data class MomentToggle(val quality: SendQuality? = null) {
    val on: Boolean get() = quality != null

    /** On starts from [momentSetting], the Moments app's own send quality. */
    fun toggled(momentSetting: SendQuality): MomentToggle = MomentToggle(if (on) null else momentSetting)

    fun qualityFor(chatSetting: SendQuality): SendQuality = quality ?: chatSetting
}

/** The rule [shareMoment] enforces, read from the editor's items as the send will resolve them. */
internal fun canShareAsMoment(attachments: List<AttachmentPendingFile>): Boolean =
    attachments.isNotEmpty() && attachments.all { isPhotoOrVideo(it.sendContentType(), it.sendsAsSticker) }

/**
 * One picked item as the plan sees it: [size] is its upright pixels (a video's from its poster, so only its shape
 * counts); [edited] is a trim or any change after the pick, so it is never the picture someone else sent.
 */
data class MomentPick(
    val hash: Uuid?,
    val isVideo: Boolean,
    val size: ImageSize?,
    val durationMs: Long? = null,
    val edited: Boolean = false,
)

/** A mark of [target]'s [payloadKeys] (null: all its photos and videos). */
data class MomentPointer(val target: MessageUiModel, val payloadKeys: List<String>?)

/** [share]: the picked items' indices that go in the shared moment; [marks]: those already in the chat from someone else. */
data class MomentSharePlan(val share: List<Int>, val marks: List<MomentPointer>)

private data class Owner(val message: MessageUiModel, val payload: PayloadDescriptor)

/**
 * Splits [picks]: an unedited one whose hash a photo or video of a [loaded] message of [conversationId] from someone
 * else carries, and whose kind, shape and length agree with that payload, becomes a mark of it per [planMomentMark];
 * another unedited one the stream already holds is left out; the rest are shared. Before [moments] are read,
 * everything is shared.
 */
internal fun planMomentShare(
    picks: List<MomentPick>,
    conversationId: Uuid,
    loaded: List<MessageUiModel>,
    moments: ConversationMoments?,
    self: OdinId?,
): MomentSharePlan {
    if (moments == null) return MomentSharePlan(picks.indices.toList(), emptyList())
    val owners = HashMap<Uuid, MutableList<Owner>>()
    loaded
        .filter {
            it.conversationId == conversationId && !it.isDeleted && it.isOnServer && !it.isFromActiveUser(self) &&
                it.dataType != ChatProtocol.ChatMomentMessageDataType
        }
        .sortedBy { it.created }
        .forEach { message ->
            val messageHashes = message.sourceHashes()
            message.momentMedia().forEach { payload ->
                messageHashes[payload.key]?.let { owners.getOrPut(it, ::mutableListOf) += Owner(message, payload) }
            }
        }
    val share = mutableListOf<Int>()
    val picksByMessage = LinkedHashMap<Uuid, MutableList<IndexedValue<Owner>>>()
    picks.forEachIndexed { index, pick ->
        val hash = pick.hash?.takeUnless { pick.edited }
        val owner = hash?.let(owners::get)?.firstOrNull { pick.agreesWith(it.payload) }
        when {
            owner != null -> picksByMessage.getOrPut(owner.message.id, ::mutableListOf) += IndexedValue(index, owner)
            hash != null && hash in moments.mediaKeys -> Unit
            else -> share += index
        }
    }
    val marks = picksByMessage.values.mapNotNull { matched ->
        val target = matched.first().value.message
        val keys = matched.mapTo(LinkedHashSet()) { it.value.payload.key }.toList()
        (planMomentMark(target, keys, moments.mediaKeys) as? MomentMarkPlan.Send)?.let { MomentPointer(target, it.payloadKeys) }
    }
    return MomentSharePlan(share, marks)
}

/** Whether [payload] can be an encoding of this pick: same kind and shape, no larger (exact when sent untouched), and as long. */
internal fun MomentPick.agreesWith(payload: PayloadDescriptor): Boolean {
    val pick = size?.takeIf { it.pixelWidth > 0 && it.pixelHeight > 0 } ?: return false
    val (width, height, untouched) = if (isVideo) {
        if (!payload.isVideo()) return false
        val video = payload.descriptorInfo() as? DescriptorContent.VideoFile ?: return false
        val sentMs = video.durationMs?.takeIf { it > 0 }
        if (durationMs != null && sentMs != null && abs(sentMs - durationMs) > DURATION_SLACK_MS) return false
        Triple(video.widthPx, video.heightPx, false)
    } else {
        if (!payload.isImage()) return false
        val image = payload.imageFile() ?: return false
        Triple(image.pixelWidth ?: 0, image.pixelHeight ?: 0, image.original == true)
    }
    if (width <= 0 || height <= 0) return false
    val pickShape = pick.pixelWidth.toDouble() / pick.pixelHeight
    if (abs(width.toDouble() / height - pickShape) > SHAPE_SLACK * pickShape) return false
    return when {
        isVideo -> true
        untouched -> width == pick.pixelWidth && height == pick.pixelHeight
        else -> width <= pick.pixelWidth && height <= pick.pixelHeight
    }
}

// A re-encode rounds each side to whole (a video's to even) pixels.
private const val SHAPE_SLACK = 0.02
private const val DURATION_SLACK_MS = 1_000L
