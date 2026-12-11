package id.homebase.chat.moments

import id.homebase.api.client.drives.files.DescriptorContent
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.api.client.drives.files.ThumbnailDescriptor
import id.homebase.api.image.ArgbImage
import id.homebase.api.image.ImageFormat
import id.homebase.api.image.ImageOutput
import id.homebase.api.image.ImageSize
import id.homebase.api.image.ImageUtils
import id.homebase.api.image.renderImages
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
data class MomentPointer(val target: MessageUiModel, val payloadKeys: List<String>?, val pickIndices: List<Int> = emptyList())

/** [share]: the picked items' indices that go in the shared moment; [marks]: those already in the chat from someone else. */
data class MomentSharePlan(val share: List<Int>, val marks: List<MomentPointer>)

private data class Owner(val message: MessageUiModel, val payload: PayloadDescriptor)

/**
 * Splits [picks]: an unedited one whose hash a photo or video of a [loaded] message of [conversationId] from someone
 * else carries, whose kind, shape and length agree with that payload and which [samePicture] confirms, becomes a mark
 * of it per [planMomentMark]; another unedited one my own moments already hold, or someone else's moment holds and
 * the same checks confirm, is left out; the rest are shared. Before [moments] are read, everything is shared.
 */
internal suspend fun planMomentShare(
    picks: List<MomentPick>,
    conversationId: Uuid,
    loaded: List<MessageUiModel>,
    moments: ConversationMoments?,
    self: OdinId?,
    samePicture: suspend (pickIndex: Int, payload: PayloadDescriptor) -> Boolean,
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
        suspend fun confirms(payload: PayloadDescriptor) = pick.agreesWith(payload) && samePicture(index, payload)
        val owner = hash?.let(owners::get)?.firstOrNull { confirms(it.payload) }
        when {
            owner != null -> picksByMessage.getOrPut(owner.message.id, ::mutableListOf) += IndexedValue(index, owner)
            hash == null -> share += index
            hash in moments.myMediaKeys -> Unit
            moments.othersMedia[hash]?.let { confirms(it) } == true -> Unit
            else -> share += index
        }
    }
    val marks = picksByMessage.values.mapNotNull { matched ->
        val target = matched.first().value.message
        val keys = matched.mapTo(LinkedHashSet()) { it.value.payload.key }.toList()
        (planMomentMark(target, keys, moments.mediaKeys) as? MomentMarkPlan.Send)?.let { plan ->
            val sent = plan.payloadKeys.orEmpty()
            MomentPointer(target, plan.payloadKeys, matched.filter { it.value.payload.key in sent }.map { it.index })
        }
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

/**
 * Whether [picture] (a pick's encoded bytes, or a video's poster) shows what [preview], a payload's inline preview,
 * shows: the pick rendered upright at the preview's size, by mean absolute difference per channel. The preview is
 * the sender's to write, so this catches a mistaken match, not a deliberate one.
 */
internal suspend fun looksLike(picture: ByteArray, preview: ThumbnailDescriptor): Boolean {
    val theirs = preview.content?.bytes?.let(ImageUtils::decodeToArgb) ?: return false
    val rendered = renderImages(picture) {
        listOf(
            ImageOutput(
                width = theirs.width, height = theirs.height, quality = 100, maxBytes = Int.MAX_VALUE,
                format = ImageFormat.PNG, keepColorProfile = false,
            ),
        )
    }.images.single()
    val mine = ImageUtils.decodeToArgb(rendered.bytes) ?: return false
    return (meanAbsoluteDifference(mine, theirs) ?: return false) <= LOOKS_ALIKE_MAX_DIFFERENCE
}

/** Mean absolute difference of two same-sized images' red, green and blue, 0 to 255; null when their sizes differ. */
internal fun meanAbsoluteDifference(a: ArgbImage, b: ArgbImage): Double? {
    if (a.width != b.width || a.height != b.height || a.pixels.isEmpty()) return null
    var total = 0L
    for (i in a.pixels.indices) {
        val p = a.pixels[i]
        val q = b.pixels[i]
        total += abs((p shr 16 and 0xFF) - (q shr 16 and 0xFF)) +
            abs((p shr 8 and 0xFF) - (q shr 8 and 0xFF)) +
            abs((p and 0xFF) - (q and 0xFF))
    }
    return total.toDouble() / (a.pixels.size * 3)
}

// An inline preview is a few dozen lossy pixels; another picture of the same scene still lands far above this.
private const val LOOKS_ALIKE_MAX_DIFFERENCE = 24.0

// A re-encode rounds each side to whole (a video's to even) pixels.
private const val SHAPE_SLACK = 0.02
private const val DURATION_SLACK_MS = 1_000L
