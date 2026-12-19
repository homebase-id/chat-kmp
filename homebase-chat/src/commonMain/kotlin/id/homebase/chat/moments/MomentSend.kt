package id.homebase.chat.moments

import id.homebase.api.client.drives.files.PayloadDescriptor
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

typealias ShareSender = suspend (send: suspend () -> Unit) -> Unit

sealed interface MomentShareOutcome {
    data object Shared : MomentShareOutcome
    /** Nothing was sent: every item already was a moment here. */
    data object AlreadyMoment : MomentShareOutcome
    /** Some of it went; [failed] didn't, [unsent] are the picks that went nowhere, and [captionSent] the caption went with a mark. */
    data class Partial(
        val failed: MomentSharePart,
        val error: Throwable,
        val unsent: List<Int>,
        val captionSent: Boolean,
    ) : MomentShareOutcome
    data class Failed(val error: Throwable) : MomentShareOutcome
}

enum class MomentSharePart { Share, Marks }

enum class MomentMarkResult { Sent, AlreadyMoment, Busy, NotLoaded }

/** A mark that couldn't be sent: its message was busy, or the moments it is checked against weren't read. */
class MomentMarkNotSent(val result: MomentMarkResult) : IllegalStateException("The mark wasn't sent: $result")

/**
 * Shares [attachments] as one moment, except those already in the chat from someone else, which [mark] points at
 * instead ([planMomentShare]). The shared part goes first; [description] goes with it, else with the first mark
 * sent. Each part stands alone; a mark that is busy or can't be checked fails. Hashes that can't be read leave every
 * item shared.
 */
suspend fun ChatMessageSenderService.shareOrMarkMoment(
    conversationId: Uuid,
    description: String,
    attachments: List<AttachmentInput>,
    picks: List<MomentPick>,
    loaded: List<MessageUiModel>,
    moments: ConversationMoments?,
    self: OdinId?,
    fileOperationsProvider: FileOperationsProvider,
    quality: SendQuality,
    mark: suspend (pointer: MomentPointer, description: String?) -> MomentMarkResult,
    samePicture: suspend (pickIndex: Int, payload: PayloadDescriptor) -> Boolean,
    onShared: (sourceHashes: Set<Uuid>) -> Unit = {},
    shareId: Uuid,
    sendShare: ShareSender,
    onNothingToShare: () -> Unit = {},
    onSending: suspend (messageId: Uuid) -> Unit = {},
    sentAt: UnixTimeUtc = UnixTimeUtc.now(),
): MomentShareOutcome {
    require(picks.size == attachments.size) { "one pick per attachment" }
    val hashes = readSourceHashes(attachments, fileOperationsProvider)
    val plan = planMomentShare(picks.mapIndexed { i, pick -> pick.copy(hash = hashes[i]) }, conversationId, loaded, moments, self, samePicture)
    var captioned = false
    var shareError: Throwable? = null
    if (plan.share.isNotEmpty()) {
        shareError = attempt("share") {
            onSending(shareId)
            sendShare {
                shareMoment(
                    messageId = shareId,
                    conversationId = conversationId,
                    description = description,
                    attachments = plan.share.map { attachments[it].copy(sourceHash = hashes[it]) },
                    sentAt = sentAt,
                    fileOperationsProvider = fileOperationsProvider,
                    quality = quality,
                )
            }
            captioned = true
            onShared(plan.share.mapNotNullTo(HashSet()) { hashes[it] })
        }
    } else {
        onNothingToShare()
    }
    val unsent = if (shareError != null) plan.share.toMutableList() else mutableListOf()
    val anyShared = captioned
    var marked = false
    var markError: Throwable? = null
    plan.marks.forEach { pointer ->
        val error = attempt("mark of ${pointer.target.id}") {
            when (val result = mark(pointer, description.takeUnless { captioned })) {
                MomentMarkResult.Sent -> {
                    captioned = true
                    marked = true
                }
                MomentMarkResult.AlreadyMoment -> Unit
                MomentMarkResult.Busy, MomentMarkResult.NotLoaded -> throw MomentMarkNotSent(result)
            }
        }
        if (error != null) unsent += pointer.pickIndices
        markError = markError ?: error
    }
    val error = shareError ?: markError
    return when {
        error == null -> if (anyShared || marked) MomentShareOutcome.Shared else MomentShareOutcome.AlreadyMoment
        !anyShared && !marked -> MomentShareOutcome.Failed(error)
        else -> MomentShareOutcome.Partial(
            failed = if (shareError != null) MomentSharePart.Share else MomentSharePart.Marks,
            error = error,
            unsent = unsent.sorted(),
            captionSent = captioned,
        )
    }
}

// Throwable: an Error in a platform's code (out of memory, a missing implementation) mustn't stop the other parts.
private suspend fun attempt(what: String, block: suspend () -> Unit): Throwable? =
    try {
        block()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Logger.w(tag = "MomentSend", throwable = e) { "Moment share: the $what failed" }
        e
    }

private suspend fun readSourceHashes(attachments: List<AttachmentInput>, fileOperationsProvider: FileOperationsProvider): List<Uuid?> =
    try {
        MessageAttachmentBuilder.sourceHashes(attachments, fileOperationsProvider)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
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
 * Takes [payloadKeys]' item (null: the whole set) of [target] out of [self]'s marks, per [planMomentUnmark], and,
 * when [target] is mine, out of everyone else's by a retraction each ([planMomentRetractions]); the marked message
 * stays. Each change stands alone: one that throws doesn't stop the rest.
 */
suspend fun ChatMessageSenderService.unmarkMoment(
    target: MessageUiModel,
    payloadKeys: List<String>?,
    momentStream: MomentStream,
    actions: ChatMessageActionService,
    self: OdinId?,
): MomentUnmarkResult {
    val moments = momentStream.conversationMoments(target.conversationId, self)
    val changes = planMomentUnmark(target, moments.mine[target.id].orEmpty(), payloadKeys)
    val retractions = othersMarksRetractions(target, payloadKeys, moments, self)
    if (changes.isEmpty() && retractions.isEmpty()) return MomentUnmarkResult.NothingToRemove
    val work = changes.map { change ->
        suspend {
            when (change) {
                is MarkChange.Delete -> actions.deleteMessage(change.markId, deleteForEveryone = true)
                is MarkChange.Edit -> narrowMark(change, momentStream)
            }
        }
    } + retractions
    return if (allStandAlone(work)) MomentUnmarkResult.Removed else MomentUnmarkResult.Incomplete
}

/** When [target] is mine, a retraction of [payloadKeys]' item (null: all) from each of everyone else's marks of it. */
private fun ChatMessageSenderService.othersMarksRetractions(
    target: MessageUiModel,
    payloadKeys: List<String>?,
    moments: ConversationMoments,
    self: OdinId?,
): List<suspend () -> Boolean> {
    if (!target.isPostedBy(self)) return emptyList()
    return planMomentRetractions(moments.others[target.id].orEmpty(), payloadKeys).map { retraction ->
        suspend {
            sendMomentRetraction(retraction, target.conversationId)
            true
        }
    }
}

internal suspend fun ChatMessageSenderService.sendMomentRetraction(retraction: MomentRetraction, conversationId: Uuid) {
    sendNewTypedMessage(
        messageUniqueId = Uuid.random(),
        conversationId = conversationId,
        content = MessageContent.Moment(MomentDescriptor.retracting(retraction.markId, retraction.keys)),
        previousMessageUniqueId = null,
    )
}

/** Hides from my stream, on my devices only, everyone else's marks of [target] naming [payloadKeys]' item (null: any). */
suspend fun hideMoments(
    target: MessageUiModel,
    payloadKeys: List<String>?,
    momentStream: MomentStream,
    actions: ChatMessageActionService,
    self: OdinId?,
): MomentUnmarkResult {
    val ids = planMomentHide(momentStream.conversationMoments(target.conversationId, self).others[target.id].orEmpty(), payloadKeys)
    if (ids.isEmpty()) return MomentUnmarkResult.NothingToRemove
    val work = ids.map { id ->
        suspend {
            actions.hideMoment(id)
            true
        }
    }
    return if (allStandAlone(work)) MomentUnmarkResult.Removed else MomentUnmarkResult.Incomplete
}

private suspend fun allStandAlone(work: List<suspend () -> Boolean>): Boolean = coroutineScope {
    work.map { step ->
        async {
            try {
                step()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = "MomentSend", throwable = e) { "A moment remove or hide step failed" }
                false
            }
        }
    }.awaitAll().all { it }
}

enum class ViewerRemovalResult { Removed, OthersMarksKept }

/**
 * Takes [moment] out of my stream as [viewerRemoval] decides; throws when it couldn't. Removing my share, or my mark
 * of my own photos, then takes them out of everyone else's marks, as [unmarkMoment] does from the chat; a retraction
 * that fails there leaves my moment removed and gives [ViewerRemovalResult.OthersMarksKept].
 */
suspend fun ChatMessageSenderService.removeFromViewer(
    moment: ChatMoment,
    momentStream: MomentStream,
    actions: ChatMessageActionService,
    self: OdinId?,
): ViewerRemovalResult {
    val id = moment.momentMessageId
    val conversationId = moment.message.conversationId
    val removal = moment.viewerRemoval(self)
    val othersMarks = when (removal) {
        MomentViewerRemoval.RetractShare -> moment.message to null
        MomentViewerRemoval.DeleteMark -> moment.source to moment.message.momentDescriptor()?.keys
        else -> null
    }?.let { (target, keys) -> othersMarksRetractions(target, keys, momentStream.conversationMoments(conversationId, self), self) }
    when (removal) {
        MomentViewerRemoval.RetractShare -> editMomentDescriptor(id, momentStream) { it.copy(retracted = true) }
        MomentViewerRemoval.DeleteMark -> check(actions.deleteMessage(id, deleteForEveryone = true)) { "The mark $id wasn't deleted" }
        MomentViewerRemoval.RetractMark -> sendMomentRetraction(MomentRetraction(id, null), conversationId)
        MomentViewerRemoval.Hide -> actions.hideMoment(id)
    }
    return if (othersMarks == null || allStandAlone(othersMarks)) ViewerRemovalResult.Removed else ViewerRemovalResult.OthersMarksKept
}

/** Edits my moment's description in place; [description] is trimmed and capped as a share's is. */
suspend fun ChatMessageSenderService.describeMoment(momentId: Uuid, description: String, momentStream: MomentStream) =
    editMomentDescriptor(momentId, momentStream) { it.copy(description = description.toDescription()) }

private suspend fun ChatMessageSenderService.editMomentDescriptor(
    momentId: Uuid,
    momentStream: MomentStream,
    change: (MomentDescriptor) -> MomentDescriptor,
) {
    val message = momentStream.message(momentId) ?: error("The moment $momentId is gone")
    val descriptor = message.momentDescriptor() ?: error("The moment $momentId has no descriptor")
    updateMomentDescriptor(message, change(descriptor))
}

private suspend fun ChatMessageSenderService.narrowMark(change: MarkChange.Edit, momentStream: MomentStream): Boolean {
    val mark = momentStream.message(change.markId) ?: return false
    val descriptor = mark.momentDescriptor() ?: return false
    updateMomentDescriptor(mark, descriptor.narrowedTo(change.keys))
    return true
}

private suspend fun ChatMessageSenderService.updateMomentDescriptor(message: MessageUiModel, descriptor: MomentDescriptor) {
    updateMessage(
        messageId = message.id,
        versionTag = message.versionTag,
        content = MessageContentParser.serialize(MessageContent.Moment(descriptor)),
    )
}

enum class MomentUnmarkResult { Removed, NothingToRemove, Incomplete }
