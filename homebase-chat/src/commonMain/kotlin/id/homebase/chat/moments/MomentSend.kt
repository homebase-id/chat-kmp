package id.homebase.chat.moments

import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.image.SendQuality
import id.homebase.chat.data.MessageUiModel
import id.homebase.api.common.OdinId
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.services.ChatMessageSenderService
import co.touchlab.kermit.Logger
import id.homebase.chat.services.content.MessageContentParser
import kotlinx.coroutines.CancellationException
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

enum class MomentShareOutcome { Shared, AlreadyMoment }

/**
 * Shares [attachments] as one moment, except those already in the chat from someone else, which [mark] points at
 * instead ([planMomentShare]); with nothing left to share, the first mark carries [description]. Hashes that can't be
 * read leave every item shared.
 */
suspend fun ChatMessageSenderService.shareOrMarkMoment(
    conversationId: Uuid,
    description: String,
    attachments: List<AttachmentInput>,
    loaded: List<MessageUiModel>,
    moments: ConversationMoments?,
    self: OdinId?,
    fileOperationsProvider: FileOperationsProvider,
    quality: SendQuality,
    mark: suspend (pointer: MomentPointer, description: String?) -> Unit,
    sentAt: UnixTimeUtc = UnixTimeUtc.now(),
): MomentShareOutcome {
    val hashes = readSourceHashes(attachments, fileOperationsProvider)
    val plan = planMomentShare(hashes, loaded, moments, self)
    plan.marks.forEachIndexed { index, pointer ->
        mark(pointer, description.takeIf { plan.share.isEmpty() && index == 0 })
    }
    if (plan.share.isEmpty()) return if (plan.marks.isEmpty()) MomentShareOutcome.AlreadyMoment else MomentShareOutcome.Shared
    shareMoment(
        messageId = Uuid.random(),
        conversationId = conversationId,
        description = description,
        attachments = plan.share.map { attachments[it].copy(sourceHash = hashes[it]) },
        sentAt = sentAt,
        fileOperationsProvider = fileOperationsProvider,
        quality = quality,
    )
    return MomentShareOutcome.Shared
}

private suspend fun readSourceHashes(attachments: List<AttachmentInput>, fileOperationsProvider: FileOperationsProvider): List<Uuid?> =
    try {
        MessageAttachmentBuilder.sourceHashes(attachments, fileOperationsProvider)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(tag = "MomentSend", throwable = e) { "No source hashes for a moment share; sharing every item" }
        attachments.map { null }
    }

/** Marks [target]'s photos and videos named by [payloadKeys] (null: all of them) as a moment. */
suspend fun ChatMessageSenderService.markMoment(
    messageId: Uuid,
    target: MessageUiModel,
    payloadKeys: List<String>? = null,
    sentAt: UnixTimeUtc = UnixTimeUtc.now(),
    description: String? = null,
): SendMessageResult {
    val media = target.momentMedia().map { it.key }
    require(media.isNotEmpty()) { "the target has no photos or videos" }
    require(payloadKeys == null || (payloadKeys.isNotEmpty() && payloadKeys.all { it in media })) {
        "every chosen payload must be one of the target's photos or videos"
    }
    return sendNewTypedMessage(
        messageUniqueId = messageId,
        conversationId = target.conversationId,
        content = MessageContent.Moment(MomentDescriptor.marking(target, payloadKeys, description)),
        previousMessageUniqueId = null,
        userDate = sentAt,
    )
}

/**
 * Takes [payloadKeys]' item (null: the whole set) of [target] out of [self]'s marks, per [planMomentUnmark]; the
 * marked message stays. Each change stands alone: one that throws doesn't stop the rest.
 */
suspend fun ChatMessageSenderService.unmarkMoment(
    target: MessageUiModel,
    payloadKeys: List<String>?,
    momentStream: MomentStream,
    actions: ChatMessageActionService,
    self: OdinId?,
): MomentUnmarkResult {
    val myMarks = momentStream.conversationMoments(target.conversationId, self).mine[target.id].orEmpty()
    val changes = planMomentUnmark(target, myMarks, payloadKeys)
    if (changes.isEmpty()) return MomentUnmarkResult.NothingToRemove
    val done = coroutineScope {
        changes.map { change ->
            async {
                try {
                    when (change) {
                        is MarkChange.Delete -> actions.deleteMessage(change.markId, deleteForEveryone = true)
                        is MarkChange.Edit -> narrowMark(change, momentStream)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(tag = "MomentSend", throwable = e) { "Unmark change $change failed" }
                    false
                }
            }
        }.awaitAll()
    }
    return if (done.all { it }) MomentUnmarkResult.Removed else MomentUnmarkResult.Incomplete
}

private suspend fun ChatMessageSenderService.narrowMark(change: MarkChange.Edit, momentStream: MomentStream): Boolean {
    val mark = momentStream.message(change.markId) ?: return false
    val descriptor = (mark.messageContent as? MessageContent.Moment)?.descriptor ?: return false
    updateMessage(
        messageId = mark.id,
        versionTag = mark.versionTag,
        content = MessageContentParser.serialize(MessageContent.Moment(descriptor.narrowedTo(change.keys))),
    )
    return true
}

enum class MomentUnmarkResult { Removed, NothingToRemove, Incomplete }
