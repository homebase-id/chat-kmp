package id.homebase.chat.moments

import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.image.SendQuality
import id.homebase.chat.data.MessageUiModel
import id.homebase.api.common.OdinId
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.services.ChatMessageSenderService
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.SendMessageResult
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.builder.MessageAttachmentBuilder
import id.homebase.chat.services.builder.isPhotoOrVideo
import id.homebase.chat.services.content.MessageContent
import kotlin.uuid.Uuid

/** Shares [attachments] (photos and videos) as one moment whose description is [description]. */
suspend fun ChatMessageSenderService.shareMoment(
    messageId: Uuid,
    conversationId: Uuid,
    description: String,
    attachments: List<AttachmentInput>,
    sentAt: UnixTimeUtc,
    fileOperationsProvider: FileOperationsProvider,
    quality: SendQuality,
): SendMessageResult {
    require(attachments.isNotEmpty()) { "a moment has at least one photo or video" }
    require(attachments.all { it.isPhotoOrVideo() }) { "a moment holds only photos and videos" }
    val bundle = MessageAttachmentBuilder.build(
        attachments = attachments,
        fileOperationsProvider = fileOperationsProvider,
        quality = quality,
        sourceHashes = true,
        payloadKeyFactory = { index, _ -> "${ChatProtocol.PAYLOAD_KEY_MESSAGE_WEB}$index" },
    )
    return sendNewTypedMessage(
        messageUniqueId = messageId,
        conversationId = conversationId,
        content = MessageContent.Moment(MomentDescriptor.shared(description, bundle.sourceHashes)),
        previousMessageUniqueId = null,
        payloadBundle = bundle,
        userDate = sentAt,
    )
}

/** Marks [target]'s photos and videos named by [payloadKeys] (null: all of them) as a moment. */
suspend fun ChatMessageSenderService.markMoment(
    messageId: Uuid,
    target: MessageUiModel,
    payloadKeys: List<String>? = null,
    sentAt: UnixTimeUtc = UnixTimeUtc.now(),
): SendMessageResult {
    val media = target.momentMedia().map { it.key }
    require(media.isNotEmpty()) { "the target has no photos or videos" }
    require(payloadKeys == null || (payloadKeys.isNotEmpty() && payloadKeys.all { it in media })) {
        "every chosen payload must be one of the target's photos or videos"
    }
    return sendNewTypedMessage(
        messageUniqueId = messageId,
        conversationId = target.conversationId,
        content = MessageContent.Moment(MomentDescriptor.marking(target, payloadKeys)),
        previousMessageUniqueId = null,
        userDate = sentAt,
    )
}

/** Deletes for everyone [self]'s marks of [target] covering [payloadKeys] (null: all); the marked message stays. Returns how many went. */
suspend fun ChatMessageActionService.unmarkMoment(
    target: MessageUiModel,
    payloadKeys: List<String>?,
    momentStream: MomentStream,
    self: OdinId?,
): Int {
    val marks = momentStream.conversationMoments(target.conversationId, self).mine[target.id].orEmpty().toRemove(payloadKeys)
    return coroutineScope {
        marks.map { async { deleteMessage(it.id, deleteForEveryone = true) } }.awaitAll().count { it }
    }
}
