package id.homebase.chat.conversationlist

import id.homebase.api.image.SendQuality
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.chat.contactcard.ContactCardDescriptor
import id.homebase.chat.services.renderer.PayloadRenderer
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.MessageUiModel
import id.homebase.core.gallery.GalleryImage
import io.github.vinceglb.filekit.PlatformFile
import kotlin.uuid.Uuid

sealed interface ConversationListUiAction {
    data class ConversationClicked(val conversationId: Uuid, val messageId: Uuid?) :
        ConversationListUiAction

    data object BackClicked : ConversationListUiAction
    data object ArchiveBackClicked : ConversationListUiAction
    data object SearchClicked : ConversationListUiAction
    data object SearchBackClicked : ConversationListUiAction
    data object SearchMessagesClicked : ConversationListUiAction
    data object SearchMessagesBackClicked : ConversationListUiAction
    data object SearchMessagesNavigateNext : ConversationListUiAction
    data object SearchMessagesNavigatePrevious : ConversationListUiAction
    data object NewConversationClicked : ConversationListUiAction
    data object ClearSelection : ConversationListUiAction

    /** Record the current #1 conversation as the one the user has seen. Dispatched whenever the
     *  list leaves the screen, and once per return to it. */
    data object SnapshotListTop : ConversationListUiAction

    /** Combined leave-and-delete for a group conversation the user is still in.
     *  Service-side: calls [ConversationService.leaveGroup] then
     *  [ConversationService.deleteConversation] in sequence so the user does not
     *  have to do both in two separate UI flows. */
    data class ConfirmLeaveAndDeleteConversation(val conversationId: Uuid) : ConversationListUiAction

    /** Three outcomes from the [ConversationListUiDialog.IntroducePreflight]
     *  dialog. The dialog presents the user with non-Ready recipients and these
     *  actions are how they choose what to do. The original `message` is passed
     *  through so the VM doesn't have to reach back into UI state for it. */
    data class IntroduceSendAnyway(val conversationId: Uuid, val message: String) : ConversationListUiAction

    /** Send only to the recipients that came back as
     *  [id.homebase.api.client.connections.IntroductionPreflightStatus.Ready]
     *  in the preflight result; skip the others. */
    data class IntroduceSendReadyOnly(
        val conversationId: Uuid,
        val readyRecipients: List<id.homebase.api.common.OdinId>,
        val message: String,
    ) : ConversationListUiAction

    /**
     * "Check again" in the preflight dialog — re-runs the preflight call and
     * replaces the dialog's result with the fresh one. Offered only when the
     * result contains at least one retryable entry
     * ([id.homebase.api.client.connections.IntroductionPreflightResult.hasRetryableRecipient]),
     * i.e. a failure the recipient's server may recover from on its own; a
     * missing permission or an unconfirmed connection needs a human first and
     * gets no retry button.
     *
     * If the retry comes back all-Ready the introduction is sent, matching what
     * would have happened had the first preflight succeeded.
     */
    data class IntroduceRetryPreflight(
        val conversationId: Uuid,
        val message: String,
    ) : ConversationListUiAction

    /** Dismiss the preflight dialog without sending. Equivalent to closing the dialog. */
    data object IntroduceCancel : ConversationListUiAction
    data object FilterByUnreadClicked : ConversationListUiAction
    data object ClearFilterByUnreadClicked : ConversationListUiAction
    data object ShowArchivedMessagesClicked : ConversationListUiAction
    data class ConnectIdentities(val identities: List<OdinId>) : ConversationListUiAction
    data class ConnectToIdentity(val odinId: OdinId) : ConversationListUiAction
    data class OpenConnectionRequestInOwnerConsole(val odinId: OdinId) : ConversationListUiAction
    data class OpenSendConnectionRequestDialog(val odinId: OdinId) : ConversationListUiAction
    data object DismissSheet : ConversationListUiAction
    data class SendMessage(
        val conversationId: Uuid,
        val payloadRenderers: List<PayloadRenderer> = emptyList(),
    ) : ConversationListUiAction

    data class SendFile(
        val conversationId: Uuid,
        val message: String,
        val attachments: List<AttachmentPendingFile>,
        val viewOnce: Boolean = false,
    ) : ConversationListUiAction

    /** The editor's set shared as one moment at [quality], this send's own. */
    data class ShareMoment(
        val conversationId: Uuid,
        val description: String,
        val attachments: List<AttachmentPendingFile>,
        val quality: SendQuality,
    ) : ConversationListUiAction

    data class AttachGalleryItem(
        val conversationId: Uuid,
        val files: List<GalleryImage>,
    ) : ConversationListUiAction

    data class AttachPlatformFile(
        val conversationId: Uuid,
        val files: List<PlatformFile>,
        val isImage: Boolean = false,
    ) : ConversationListUiAction

    data class UnAttachFile(
        val conversationId: Uuid,
        val id: Uuid,
    ) : ConversationListUiAction

    data class ShareMedia(val messageId: Uuid, val payloadKey: String) : ConversationListUiAction

    data class SaveMediaToVault(val messageId: Uuid, val payloadKey: String) : ConversationListUiAction

    data class CopyImage(val messageId: Uuid, val payloadKey: String) : ConversationListUiAction

    data class ShareMessage(val message: MessageUiModel) : ConversationListUiAction
    data class DownloadMedia(val messageId: Uuid, val payloadKey: String) : ConversationListUiAction
    data class DownloadVideoMedia(
        val fileId: Uuid,
        val payloadKey: String,
        val keyHeader: KeyHeader,
        val payload: PayloadDescriptor,
    ) : ConversationListUiAction

    data class SaveFile(val file: AttachmentPendingFile) : ConversationListUiAction

    data class MediaClicked(val message: MessageUiModel, val payloadKey: String) :
        ConversationListUiAction

    data class ShowMoreClicked(val conversationId: Uuid, val messageId: Uuid) :
        ConversationListUiAction

    data object CloseFullScreenOverlay : ConversationListUiAction

    data class OpenSendTo(val caption: String, val viewOnce: Boolean) : ConversationListUiAction
    data class SendToSelectRecipient(val recipient: RecipientModel) : ConversationListUiAction
    data object CloseSendTo : ConversationListUiAction
    data object ConfirmSendTo : ConversationListUiAction

    /** The view-once viewer went away, by any route; consumes the item. */
    data class ViewOnceViewerClosed(val conversationId: Uuid, val messageId: Uuid) : ConversationListUiAction

    data class ViewOnceReact(val conversationId: Uuid, val messageId: Uuid, val emoji: String) : ConversationListUiAction

    data class ViewOnceScreenshot(val conversationId: Uuid, val messageId: Uuid) : ConversationListUiAction

    data class ViewOnceReply(val messageId: Uuid) : ConversationListUiAction

    /**
     * Persist where the user is reading in this conversation. The anchor is
     * the uniqueId of the topmost visible message (resolved by the pane from
     * its [androidx.compose.foundation.lazy.LazyListState]); the offset is
     * pixel offset within that anchor item. On next open we look the anchor
     * up against the freshly-loaded message list to recover the index — that
     * keeps the saved position meaningful even when new messages arrived
     * between sessions or when paging eventually shifts indices on prepend.
     *
     * `anchorMessageId == null` means the pane couldn't resolve the visible
     * window to a real message (empty list, all-non-message rows) and the VM
     * should ignore the dispatch.
     */
    data class SaveScrollPosition(
        val conversationId: Uuid,
        val anchorMessageId: Uuid?,
        val firstVisibleItemScrollOffset: Int,
    ) : ConversationListUiAction

    data object ClearScrollTrigger : ConversationListUiAction
    data object ClearHighlightedMessage : ConversationListUiAction

    data class ShowConversationSettings(val conversation: ConversationUiModel) :
        ConversationListUiAction

    data class DeleteConversation(val conversationId: Uuid) : ConversationListUiAction
    data class ConfirmDeleteConversation(val conversationId: Uuid) : ConversationListUiAction
    /** [isUndo] marks the inverse of a just-confirmed archive, which must not offer an undo of its own. */
    data class ArchiveConversation(
        val conversationId: Uuid,
        val isUndo: Boolean = false,
    ) : ConversationListUiAction

    data class UnarchiveConversation(
        val conversationId: Uuid,
        val isUndo: Boolean = false,
    ) : ConversationListUiAction


    data class ClearConversation(val conversationId: Uuid) : ConversationListUiAction

    data class IntroduceEveryone(val conversationId: Uuid) : ConversationListUiAction
    data class ShowContactInfo(val odinId: String) : ConversationListUiAction
    data class ShowMessageInfo(val message: MessageUiModel) : ConversationListUiAction
    data class ReplyToMessage(val message: MessageUiModel, val payloadKey: String? = null) : ConversationListUiAction
    data class BattleDiceRoll(val message: MessageUiModel) : ConversationListUiAction
    data object CancelBattleDiceRoll : ConversationListUiAction
    data class ForwardMessage(val message: MessageUiModel) : ConversationListUiAction
    data class ForwardMessageSend(val message: MessageUiModel, val recipients: List<RecipientModel>) : ConversationListUiAction

    data class ChooseChatForFile(val path: String, val name: String) : ConversationListUiAction
    data class SendFileTo(val recipient: RecipientModel) : ConversationListUiAction
    data object CancelSendFile : ConversationListUiAction
    data class ForwardMessageSelectRecipient(val recipient: RecipientModel) : ConversationListUiAction
    data object CancelReplyToMessage : ConversationListUiAction
    data class EditMessage(val messageId: Uuid, val versionTag: Uuid, val ignoreDraft: Boolean) :
        ConversationListUiAction

    data object EditMessageSave : ConversationListUiAction
    data object CancelEditMessage : ConversationListUiAction

    /** Persist the composer draft for the active conversation right now (#1122). */
    data object FlushDraft : ConversationListUiAction
    data object RetryInitialSync : ConversationListUiAction
    data class DeleteMessage(val messageId: Uuid) : ConversationListUiAction
    data class DeleteMessageForMe(val messageId: Uuid) : ConversationListUiAction
    data class DeleteMessageForEveryone(val messageId: Uuid) : ConversationListUiAction

    data class TogglePinConversation(val conversationId: Uuid) : ConversationListUiAction
    data class AcceptRejoin(val conversationId: Uuid) : ConversationListUiAction
    data class DeclineRejoin(val conversationId: Uuid) : ConversationListUiAction
    /**
     * Mark messages in [conversationId] as read.
     *
     * - `messages = null` means "mark everything in the conversation read"
     *   (the bulk-menu path). The handler routes this to
     *   [id.homebase.chat.services.ChatMessageActionService.markAllAsRead],
     *   which works off conversation-level state and never needs the
     *   individual rows.
     * - `messages = listOf(...)` (non-null) is the per-message / scroll-visibility
     *   path. We pass the actual [MessageUiModel]s the user just saw, so the
     *   handler doesn't have to round-trip the DB to look them back up — every
     *   field it needs (`localReadTimestamp`, `isDeleted`, `isPendingSend`,
     *   `fileId`, `userDate`, `isAuthoredBy(domain)`) is already on the model.
     */
    data class MarkAsRead(
        val conversationId: Uuid,
        val messages: List<MessageUiModel>? = null,
    ) : ConversationListUiAction
    data class ToggleReaction(val conversationId: Uuid, val messageId: Uuid, val reaction: String) :
        ConversationListUiAction

    // region Pinned messages bar (#887)

    /** Long-press menu pin/unpin toggle. Routes to pin or unpin based on the
     *  message's current [MessageUiModel.isPinned] state. */
    data class TogglePinMessage(val messageId: Uuid) : ConversationListUiAction

    /** Remove a message from the pinned bar (trailing icon in the bar / panel). */
    data class UnpinMessage(val messageId: Uuid) : ConversationListUiAction

    /** Open the "all pinned messages" bottom-sheet panel. */
    data object ShowPinnedMessagesSheet : ConversationListUiAction

    /** Tap the collapsed bar: advance to the next pin and scroll+highlight it. */
    data object CyclePinnedBar : ConversationListUiAction

    // endregion

    data class ShowReactionDetails(val messageId: Uuid) : ConversationListUiAction
    data class DecryptFile(val messageId: Uuid, val payloadKey: String) : ConversationListUiAction
    data class ScrollToMessageId(val messageId: Uuid) : ConversationListUiAction
    data object JumpToNextMention : ConversationListUiAction
    data class MentionSeen(val messageId: Uuid) : ConversationListUiAction

    /**
     * User tapped the inline reply-preview chip pinned above a message bubble.
     * The handler resolves the target via [ChatMessageStream.getMessage]
     * (in-memory window first, single DB read on miss) and chooses what to
     * surface: a typed-content target like an Event opens its detail dialog,
     * everything else falls back to [ScrollToMessageId].
     */
    data class OpenReplyTarget(val messageId: Uuid, val payloadKey: String? = null) : ConversationListUiAction
    /** The viewer opens at the first of [momentMessageIds] it still has; [alone] shows just that moment, without the list. */
    data class OpenMoment(val momentMessageIds: List<Uuid>, val alone: Boolean = false) : ConversationListUiAction
    data class MarkMoment(val message: MessageUiModel, val payloadKeys: List<String>?) : ConversationListUiAction
    data class RemoveMoment(val message: MessageUiModel, val payloadKeys: List<String>?) : ConversationListUiAction
    data class HideMoment(val message: MessageUiModel, val payloadKeys: List<String>?) : ConversationListUiAction

    /** Dismiss the host-level Event detail dialog opened from a reply target. */
    data object DismissEventDetailFromReply : ConversationListUiAction

    /** Fetch the next page of older messages into the visible window. */
    data class LoadOlderMessages(val conversationId: Uuid) : ConversationListUiAction

    data class LoadOlderMessagesFromServer(val conversationId: Uuid) : ConversationListUiAction

    /** Fetch the next page of newer messages into the visible window. */
    data class LoadNewerMessages(val conversationId: Uuid) : ConversationListUiAction

    /**
     * Reload the latest page from disk, replacing the loaded window. Dispatched
     * by the scroll-to-bottom FAB when the user is deep in history
     * (`hasNewerMessages = true`); a plain `animateScrollToItem(last)` would
     * land at the bottom of the loaded window, not the latest message.
     */
    data class ScrollToLatest(val conversationId: Uuid) : ConversationListUiAction

    /**
     * Clears [MessageListUiState.scrollToLatestRequest] after ConversationContent
     * has consumed it (animated to the latest item). Makes the scroll-follow a
     * one-time event so a later unrelated remount doesn't re-scroll.
     */
    data object ConsumeScrollToLatestRequest : ConversationListUiAction
    data object HideReactionDetails : ConversationListUiAction
    data class StartRecording(val conversationId: Uuid) : ConversationListUiAction
    data object StopRecording : ConversationListUiAction
    data object CancelRecording : ConversationListUiAction
    data object ShowRecordingHelp : ConversationListUiAction

    data class AttachClipboardImage(
        val conversationId: Uuid,
        val imageBytes: ByteArray,
    ) : ConversationListUiAction

    data object SendPastedGifAsSticker : ConversationListUiAction
    data object SendPastedGifAsGif : ConversationListUiAction
    data object DismissPastedGif : ConversationListUiAction

    /** User tapped the crop button on an image attachment. */
    data class RequestCropAttachment(
        val conversationId: Uuid,
        val attachmentId: Uuid,
    ) : ConversationListUiAction

    /** Cropper finished — replace the attachment with the cropped bytes. */
    data class ApplyCropResult(
        val conversationId: Uuid,
        val attachmentId: Uuid,
        val croppedBytes: ByteArray,
    ) : ConversationListUiAction

    /** User tapped the draw button on an image attachment. */
    data class RequestDrawAttachment(
        val conversationId: Uuid,
        val attachmentId: Uuid,
    ) : ConversationListUiAction

    /** Draw editor finished — replace the attachment with the painted bytes. */
    data class ApplyDrawResult(
        val conversationId: Uuid,
        val attachmentId: Uuid,
        val paintedBytes: ByteArray,
    ) : ConversationListUiAction

    /**
     * User tapped the "Remove background" tool on an image attachment. The handler
     * runs on-device segmentation off the main thread and, on success, swaps the
     * attachment for a transparent-PNG cut-out tagged as a sticker.
     */
    data class RemoveBackgroundAttachment(
        val conversationId: Uuid,
        val attachmentId: Uuid,
    ) : ConversationListUiAction

    /** Inline trim scrubber moved — store the chosen range, or null to clear. */
    data class ApplyTrimResult(
        val conversationId: Uuid,
        val attachmentId: Uuid,
        val trimStartMs: Long?,
        val trimEndMs: Long?,
    ) : ConversationListUiAction

    /** The quality chooser in the attachment editor. It sets Chat's setting, not this send. */
    data class SetSendQuality(val quality: SendQuality) : ConversationListUiAction

    /** User toggled Send-as-sticker on an image attachment. */
    data class ToggleStickerAttachment(
        val conversationId: Uuid,
        val attachmentId: Uuid,
    ) : ConversationListUiAction

    data class BlockUser(val authorOdinId: OdinId) : ConversationListUiAction
    data class ReportContent(val authorOdinId: OdinId?) : ConversationListUiAction

    // region Stickers

    /** Tapping a saved sticker in the tray — re-stage its bytes and send immediately. */
    data class SendSavedSticker(
        val conversationId: Uuid,
        val sticker: id.homebase.chat.services.sticker.SavedSticker,
    ) : ConversationListUiAction

    /** Long-press "Save sticker" on a received/sent sticker bubble or full-screen viewer. */
    data class SaveStickerFromMessage(
        val messageId: Uuid,
        val payloadKey: String,
    ) : ConversationListUiAction

    /** Create a sticker from a freshly-picked image, in the given conversation. */
    data class CreateStickerFromImage(
        val conversationId: Uuid,
        val bytes: ByteArray,
        val contentType: String,
    ) : ConversationListUiAction {
        override fun equals(other: Any?) = this === other || (other is CreateStickerFromImage &&
            conversationId == other.conversationId && contentType == other.contentType && bytes.contentEquals(other.bytes))
        override fun hashCode() = (conversationId.hashCode() * 31 + contentType.hashCode()) * 31 + bytes.contentHashCode()
    }
    data class SelectStickerVariant(val variant: StickerVariant) : ConversationListUiAction
    data object ConfirmStickerCreate : ConversationListUiAction
    data object DismissStickerCreate : ConversationListUiAction

    /** Remove a saved sticker from the library (tray long-press). */
    data class RemoveSticker(
        val sticker: id.homebase.chat.services.sticker.SavedSticker,
    ) : ConversationListUiAction

    /**
     * Tapping a sticker message bubble. Opens the sticker-options bottom sheet (Add/Remove +
     * Save to device) instead of the fullscreen media viewer.
     */
    data class ShowStickerOptions(
        val message: MessageUiModel,
        val payloadKey: String,
    ) : ConversationListUiAction

    /** Dismiss the sticker-options bottom sheet. */
    data object DismissStickerOptions : ConversationListUiAction

    /**
     * "Remove from my stickers" in the sticker-options sheet. Deletes the saved copy created
     * from the given source message file; does NOT delete the chat message.
     */
    data class RemoveStickerFromMessage(
        val sourceFileId: Uuid,
    ) : ConversationListUiAction

    /** Ensure the optional Stickers drive is mounted (first tray open). */
    data object EnsureStickerDriveMounted : ConversationListUiAction

    // endregion

    // region Live location sharing

    /**
     * Start (or extend) a live share on [messageId]'s location: sets liveShareUntilMs to the
     * absolute end-time derived from [durationMs] via liveShareEndTimeMs — [durationMs] may be
     * the LIVE_SHARE_INDEFINITE sentinel (share until explicitly stopped).
     */
    data class StartLiveLocationShare(
        val messageId: Uuid,
        val durationMs: Long,
    ) : ConversationListUiAction

    /** Stop the live share on [messageId]'s location: sets liveShareUntilMs = now (ENDED). */
    data class StopLiveLocationShare(
        val messageId: Uuid,
    ) : ConversationListUiAction

    /**
     * Share your live location back from someone ELSE's location bubble. Never touches their
     * message — sends a NEW lightweight live location message of your own (no map payload) and
     * starts the relay. [messageId] is the received bubble, used to resolve the conversation and,
     * when [durationMs] is null, the sender's own live end-time to mirror: a single tap on a LIVE
     * bubble shares back for exactly the sender's remaining window so both shares end together.
     * Non-null [durationMs] comes from the duration menu on a received static (fresh) bubble.
     */
    data class ShareLiveLocationBack(
        val messageId: Uuid,
        val durationMs: Long?,
    ) : ConversationListUiAction

    /** Open the Live Location map — from a live location bubble's map, or the top-bar sharing pin
     *  (#816/#1012: the pin means "live location active in either direction"; the map shows my dot
     *  plus every sharer; stop controls live in the location dashboard, reachable via the
     *  location nav icon). */
    data object OpenLiveLocationMap : ConversationListUiAction

    /** Open the full-screen share-location screen (attachment sheet → Location). */
    data class OpenShareLocation(val conversationId: Uuid) : ConversationListUiAction

    /** Open the contact book picker that sends a contact card (attachment sheet → Contact). The
     *  contact book lives in :homebase-core, which this module can't see — hence a navigation
     *  event rather than an in-place sheet. */
    data class OpenShareContact(val conversationId: Uuid) : ConversationListUiAction

    /** Open the location setup screen — from the "set up location" prompt shown when a live share
     *  can't start because location isn't ready. */
    data object OpenLocationSetup : ConversationListUiAction

    // endregion

    /** Save a received contact card to the contact book — the editor lives in :homebase-core, so
     *  this leaves the module the same way OpenShareLocation does. */
    data class SaveContactCard(
        val descriptor: ContactCardDescriptor,
        val alreadySaved: Boolean,
    ) : ConversationListUiAction

    /** Open shared files in Filesync, which lives in :homebase-core; [sharer] null for a share this identity made. */
    data class OpenFileShare(val sharer: OdinId?, val circleId: Uuid) : ConversationListUiAction

    /** Open (creating if needed) the 1:1 conversation with the identity on a shared contact card. */
    data class MessageIdentity(val odinId: String) : ConversationListUiAction
}

/** The conversation whose attachment editor set this changes, which a moment share running there must not see. */
internal fun ConversationListUiAction.changesEditorSetOf(): Uuid? = when (this) {
    is ConversationListUiAction.AttachPlatformFile -> conversationId
    is ConversationListUiAction.AttachGalleryItem -> conversationId
    is ConversationListUiAction.AttachClipboardImage -> conversationId
    is ConversationListUiAction.UnAttachFile -> conversationId
    is ConversationListUiAction.RequestCropAttachment -> conversationId
    is ConversationListUiAction.RequestDrawAttachment -> conversationId
    is ConversationListUiAction.ApplyTrimResult -> conversationId
    is ConversationListUiAction.ToggleStickerAttachment -> conversationId
    else -> null
}
