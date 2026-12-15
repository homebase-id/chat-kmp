package id.homebase.chat.moments

import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.Md5
import id.homebase.chat.conversationlist.toReplyPreview
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatMessageSenderService
import kotlin.uuid.Uuid

/** The chat message a Moments app moment becomes in [conversationId]: the same id on every device and every member's. */
fun carriedMomentId(momentId: Uuid, conversationId: Uuid): Uuid = Md5.toGuidId("moment-carry:$momentId:$conversationId")

/** The reply a Moments app comment becomes in [conversationId]. */
fun carriedCommentId(commentId: Uuid, conversationId: Uuid): Uuid = Md5.toGuidId("moment-comment-carry:$commentId:$conversationId")

/** Posts [text], a comment from the Moments app, as a reply to [moment] with id [messageId], quietly and dated [userDate]. */
suspend fun ChatMessageSenderService.carryOverComment(
    messageId: Uuid,
    moment: MessageUiModel,
    text: String,
    userDate: UnixTimeUtc,
) {
    replyToMessage(
        messageUniqueId = messageId,
        conversationId = moment.conversationId,
        replyTo = moment.toReplyPreview(),
        messageText = text,
        previousMessageUniqueId = null,
        payloadBundle = null,
        userDate = userDate,
        pushNotification = false,
        existingFileIsSuccess = true,
    )
}
