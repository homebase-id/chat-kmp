package id.homebase.chat.moments

import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.file.FileOperationsProvider
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.conversationlist.conversationIdFor
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.convo.ConversationService
import id.homebase.core.settings.SendQualityApp
import id.homebase.core.settings.UserPreferences
import kotlin.uuid.Uuid

/** A photo or video an app was asked to share as a moment isn't there any more; nothing was sent. */
class MomentSourceGone : Exception("a picked photo or video is gone")

/** A video kept as HLS couldn't be made into one file to send; nothing was sent. */
class MomentVideoNotConverted : Exception("a picked video couldn't be made into a file")

/** "Share as moment" from another app: one moment (ADDING_TYPED_MESSAGE_KIND.md, "Moment") at the Moments send quality. */
class MomentShareService(
    private val sender: ChatMessageSenderService,
    private val conversationService: ConversationService,
    private val userPreferences: UserPreferences,
    private val fileOperationsProvider: FileOperationsProvider,
) {
    /** Takes [attachments]' files: they are deleted once sent, or once the send fails, unless [keepFiles]. */
    suspend fun share(recipient: RecipientModel, description: String, attachments: List<AttachmentInput>, keepFiles: Boolean) {
        try {
            sender.shareMoment(
                messageId = Uuid.random(),
                conversationId = conversationService.conversationIdFor(recipient),
                description = description,
                attachments = attachments,
                sentAt = UnixTimeUtc.now(),
                fileOperationsProvider = fileOperationsProvider,
                quality = userPreferences.sendQuality(SendQualityApp.Moments),
            )
        } finally {
            // The send has encrypted its own copies by the time it returns.
            if (!keepFiles) attachments.forEach { fileOperationsProvider.deleteTempFile(it.filePath) }
        }
    }
}
