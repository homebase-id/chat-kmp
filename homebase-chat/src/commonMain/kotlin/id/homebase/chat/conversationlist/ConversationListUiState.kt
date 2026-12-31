package id.homebase.chat.conversationlist

import id.homebase.chat.services.convo.ConversationService
import id.homebase.api.client.payload.PeerFileRef
import id.homebase.api.image.SendQuality
import id.homebase.core.settings.SendQualityApp
import id.homebase.chat.widget.preview.PreviewFile
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Immutable
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.file.AppCacheDirs
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.common.OdinId
import id.homebase.api.image.ImageMetadata
import id.homebase.chat.event.EventDescriptor
import id.homebase.api.video.VideoProcessingPhase
import id.homebase.core.contacts.ContactUiModel
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.EmergencyLocateNotice
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.ConversationMoments
import id.homebase.chat.moments.MomentThumbnail
import id.homebase.chat.moments.UnseenMoments
import id.homebase.api.client.drives.query.TimeRowCursor
import id.homebase.chat.services.CHAT_START
import id.homebase.chat.services.LoadFailure
import id.homebase.chat.services.ReplyPreview
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.core.avatars.AppConnectionStatus
import id.homebase.core.gallery.GalleryImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.util.ScrollPosition
import id.homebase.core.widget.ReactionDisplayItem
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.mimeType
import io.github.vinceglb.filekit.name
import id.homebase.api.file.contentType
import id.homebase.api.file.detectContentTypeFromExtensionOrHint
import id.homebase.api.file.resolveContentType
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.StringResource
import kotlin.time.Instant
import kotlin.uuid.Uuid

@Immutable
data class ConversationListUiState(
    val activeConversations: ImmutableList<EnrichedConversationUiModel> = persistentListOf(),
    val conversationsContent: ConversationListContentState = ConversationListContentState.Loading,
    // Apart from conversationsContent, so closing search finds the list untouched; null while the field is empty.
    val searchContent: ConversationListContentState? = null,
    val archivedCount: Int = 0,
    val selectedConversationId: Uuid? = null,
    val filterByUnread: Boolean = false,
    val showArchived: Boolean = false,
    val isSearchActive: Boolean = false,
    val ownerSession: OwnerSession? = null,
    val downloadingFiles: Set<String> = emptySet(),
    val vaultActive: Boolean = false,
    val connectionStatus: AppConnectionStatus = AppConnectionStatus.Connecting,
    val driveIsSyncing: Boolean = false,
    val hasDriveError: Boolean = false,
    val needsAttention: Boolean = false,
    val initialSyncFailed: Boolean = false,
    val hasSyncedRows: Boolean = false,
    /**
     * Deadline of the chat-list top-bar sharing pin, else null: the later of my outgoing shares
     * (#816) and anyone sharing their live location with me (#1012, quantized live-relay
     * freshness). Computed by `globalLiveSharePinUntilMs`. Raw deadline: the pin composable derives
     * visibility from `now < untilMs` with its own ticker, so a stale past-value after expiry is
     * harmless until the next roster/relay emission. See
     * [MessageListUiState.liveSharePinInConversationUntilMs] for the per-conversation variant.
     */
    val liveSharePinAnyUntilMs: Long? = null,
    val uiDialog: ConversationListUiDialog? = null,
    /** Non-null while a long-ish service op is in flight. Drives the full-screen
     *  scrim+spinner overlay so the user gets visible feedback that something is
     *  happening; otherwise the brief delay between tap and follow-up UI feels
     *  like the app is stuck. The string is the label the overlay should display:
     *  - `chat_conversation_deleting_in_progress` — plain delete
     *  - `chat_conversation_leaving_and_deleting_in_progress` — combined leave+delete
     *  - `chat_introduce_preflight_in_progress` — introduction preflight check
     *  Null means no overlay. Cleared on both success and error. */
    val inFlightOperationLabel: StringResource? = null,
    /** Id of the #1 conversation as of the last time the list was on screen, mirrored from
     *  [id.homebase.core.settings.UserPreferences.conversationListTopId]. Compared against the
     *  current #1 by [shouldScrollToTop] on every return to the list. */
    val listTopSnapshotId: Uuid? = null,
) {
    /** Nobody to chat with yet, as far as a completed sync can say: before one, a new device looks the same. */
    val welcomesNewUser: Boolean
        get() = hasSyncedRows && !initialSyncFailed && !filterByUnread &&
            conversationsContent !is ConversationListContentState.Loading &&
            activeConversations.none { !it.conversation.isWithSelf && it.conversation.conversationState != ConversationState.Deleted }
}

@Immutable
data class NextMention(val messageId: Uuid, val userDateMs: Long, val pendingCount: Int)

@Immutable
data class MessageListUiState(
    val messages: ImmutableList<MessageListContentModel> = persistentListOf(),
    /** Action replies left out of [messages] because their card is loaded; the card shows them. */
    val agentUiReplies: ImmutableList<MessageUiModel> = persistentListOf(),
    val decryptedFiles: ImmutableMap<DecryptedFileKey, String> = persistentMapOf(),
    val userDefaultReactions: ImmutableList<String> = persistentListOf(),
    val uploadProgress: ImmutableMap<Uuid, UploadStatus> = persistentMapOf(),
    val isConnected: Boolean = true,
    val isLoadingMessages: Boolean = true,
    val scrollPosition: ScrollPosition? = null,
    val fullScreenOverlay: FullScreenOverlay? = null,
    val sendTo: SendToPicker? = null,
    val replyToMessage: MessageUiModel? = null,
    val replyToPayloadKey: String? = null,
    val sendQuality: SendQuality = SendQuality.Standard,
    /** The Moments app's send quality, where the editor's Moment toggle starts. */
    val momentSendQuality: SendQuality = SendQualityApp.Moments.default,
    val battleTargetMessage: MessageUiModel? = null,
    val isSearchActive: Boolean = false,
    val searchQuery: String = "",
    val searchResultMessageIds: List<Uuid> = emptyList(),
    val currentSearchResultIndex: Int = -1,
    val isEditingMessageId: Uuid? = null,
    val isEditingVersionTag: Uuid? = null,
    val ownerSession: OwnerSession? = null,
    val messageReactions: List<ReactionDisplayItem>? = null,
    val reactionDetailsMessageId: Uuid? = null,
    val isReactionsLoading: Boolean = false,
    /** Non-null while the sticker-tap bottom sheet is open; null otherwise. */
    val stickerOptionsSheet: StickerOptionsSheetState? = null,
    val pendingGifPaste: PendingGifPaste? = null,
    val downloadingFiles: Set<String> = emptySet(),
    val recordingData: RecordingData? = null,
    val uiSheet: MessageListUiSheet? = null,
    val isSendingMessage: Boolean = false,
    val pendingOutgoing: ImmutableList<PendingOutgoingMessage> = persistentListOf(),
    val highlightedMessageId: Uuid? = null,
    /** Oldest unread mention not yet jumped to; null hides the jump control. */
    val nextMention: NextMention? = null,
    val pinnedMessages: ImmutableList<MessageUiModel> = persistentListOf(),
    val currentPinIndex: Int = 0,
    /** True if more messages exist before the loaded window's first message.
     *  Drives the top loading-spinner row and the proximity hook's
     *  loadOlder trigger. */
    val hasOlderMessages: Boolean = false,
    /** True if more messages exist after the loaded window's last message.
     *  Set when the user opens around an anchor (centered window) or after
     *  trim discards the newer slice; drives the bottom spinner, the FAB's
     *  ScrollToLatest branch, and gates auto-follow on incoming messages. */
    val hasNewerMessages: Boolean = false,
    /**
     * When MY live share FULLY covers this conversation's recipients: the absolute end of that
     * coverage, else null. While set (and in the future), location bubbles hide their "share
     * live location" offers — no invitations to start a share that's already running (#966
     * follow-up). Deliberately a different predicate from [liveSharePinInConversationUntilMs]
     * (ANY-coverage pin) — don't unify them.
     */
    val ownLiveShareUntilMs: Long? = null,
    /**
     * Deadline of the conversation top-bar sharing pin, else null: the later of my outgoing share
     * to ANY participant of this conversation (#816 — one covered group member suffices, while
     * [ownLiveShareUntilMs] / FULL coverage stays null) and a participant sharing their live
     * location with me (#1012, quantized live-relay freshness). Computed by
     * `conversationLiveSharePinUntilMs`. Raw deadline; the pin composable handles expiry itself.
     */
    val liveSharePinInConversationUntilMs: Long? = null,
    /** A loadOlder fetch is in flight; suppresses re-entry. */
    val isLoadingOlder: Boolean = false,
    /** A loadNewer fetch is in flight; suppresses re-entry. */
    val isLoadingNewer: Boolean = false,
    /** See [id.homebase.chat.services.MessageWindow.filledFrom]; each page from the server moves it. */
    val filledFrom: TimeRowCursor? = CHAT_START,
    /** A loadOlderMessagesFromServer fetch is in flight; renders the top row as a
     *  spinner and suppresses re-entry. */
    val isLoadingOlderFromServer: Boolean = false,
    /** Why it failed: the top row says so, and nothing loads by itself. */
    val olderFromServerFailure: LoadFailure? = null,
    /** Set when the user taps a reply-preview that points at an Event message;
     *  the screen renders [id.homebase.chat.event.EventDetailDialog] keyed off
     *  this state. Null means no host-level event detail is open. */
    val replyTargetEventDetail: ReplyTargetEventDetail? = null,
    /** One-time "follow my own send to the bottom" token — a user's own send must
     *  always scroll the list to show it (#995). Armed with the new message id by
     *  every send arm in MessageActionsHandler (addMessage / replyToMessage /
     *  addMessageWithFiles); a text/reply/location send adds no placeholder, so
     *  ConversationContent waits until the id is actually present in the merged
     *  list (see [resolveOwnSendFollowTarget]) before animating to the latest item,
     *  then dispatches [ConversationListUiAction.ConsumeScrollToLatestRequest] to
     *  clear it. Null once consumed, so unrelated remounts (closing the image
     *  viewer) don't re-scroll. */
    val scrollToLatestRequest: Uuid? = null,
    val awaitingJumpMessageId: Uuid? = null,
    val savedContactIdentities: Set<OdinId> = emptySet(),
    /** Lowercased odinId -> display name, for the mention chips in message bodies. */
    val mentionNames: ImmutableMap<String, String> = persistentMapOf(),
    /** Null until the first read for the open conversation lands. */
    val moments: ConversationMoments? = null,
    /** Messages whose mark or remove is running. */
    val momentsBusy: Set<Uuid> = emptySet(),
    /** What the open conversation's Moments button shows; null when it has no moments. */
    val unseenMoments: UnseenMoments? = null,
) {
    /** The server may hold messages older than local EOS: the list loads them
     *  when it comes near its top, once local paging is exhausted. */
    val serverHasMoreOlder: Boolean get() = filledFrom != CHAT_START
}

/**
 * Snapshot of an Event message resolved from a reply-preview tap. Carries
 * everything [id.homebase.chat.event.EventDetailDialog] needs without holding
 * a reference to the live MessageUiModel — the dialog's RSVP roster fetches
 * fresh reactions, and the counts are aggregated up-front so closing the
 * dialog doesn't re-render the host.
 */
@Immutable
data class ReplyTargetEventDetail(
    val descriptor: EventDescriptor,
    val messageId: Uuid,
    val conversationId: Uuid,
    val ownReactions: ImmutableList<String>,
    val reactionSummary: ReactionSummary?,
    val organizer: OdinId?,
)

/**
 * State for the sticker-tap bottom sheet (WhatsApp-style). Opening a sticker bubble routes
 * here instead of the fullscreen viewer; the sheet offers "Add to my stickers" /
 * "Remove from my stickers" (by [isAlreadySaved]) and "Save to device".
 *
 * [sourceFileId] is the chat message's fileId — used both to remove the saved copy created
 * from this message and to recompute "already saved" when the library changes while the sheet
 * is open. [payloadKey] addresses the sticker image payload for the device-export path.
 * [stickerImage] is the render descriptor for the larger in-sheet preview (built once when the
 * sheet opens, reusing the same drive/keyHeader the bubble used).
 */
@Immutable
data class StickerOptionsSheetState(
    val messageId: Uuid,
    val payloadKey: String,
    val sourceFileId: Uuid,
    val isAlreadySaved: Boolean,
    val stickerImage: HomebaseImageData,
)

@Immutable
class PendingGifPaste(val conversationId: Uuid, val bytes: ByteArray)

@Immutable
data class PendingOutgoingMessage(
    val id: Uuid,
    val conversationId: Uuid,
    val text: String,
    val attachmentCount: Int,
    val sentAt: Instant,
    val replyPreview: ReplyPreview? = null,
    val clusterPosition: MessageClusterPosition = MessageClusterPosition.ALONE,
    val isMoment: Boolean = false,
)

internal fun MessageListUiState.withPendingSend(placeholder: PendingOutgoingMessage): MessageListUiState = copy(
    uploadProgress = (uploadProgress + (placeholder.id to UploadStatus.Preparing)).toPersistentMap(),
    pendingOutgoing = (pendingOutgoing + placeholder).toPersistentList(),
)

// Keep progress when the real bubble lands: it takes over the same message id's upload status.
internal fun MessageListUiState.withoutPendingSend(id: Uuid, clearProgress: Boolean): MessageListUiState = copy(
    uploadProgress = if (clearProgress) (uploadProgress - id).toPersistentMap() else uploadProgress,
    pendingOutgoing = pendingOutgoing.filterNot { it.id == id }.toPersistentList(),
)

internal fun messageListKey(item: Any): String = when (item) {
    is MessageListContentModel -> item.id
    is PendingOutgoingMessage -> item.id.toString()
    else -> item.hashCode().toString()
}

sealed interface MessageListUiSheet {
    data class ConnectIdentities(val identities: List<OdinId>) : MessageListUiSheet
    data class ForwardMessage(
        val message: MessageUiModel,
        val recipients: ImmutableList<RecipientGroupModel>,
        val selectedRecipients: ImmutableList<RecipientModel> = persistentListOf(),
        val searchTextState: TextFieldState = TextFieldState(),
    ) : MessageListUiSheet

    /** Full list of pinned messages for the open conversation (the "see all" panel). */
    data object PinnedMessages : MessageListUiSheet
}

sealed interface UploadStatus {
    data object Preparing : UploadStatus
    data class Processing(val progress: Float, val phase: VideoProcessingPhase = VideoProcessingPhase.COMPRESSING) : UploadStatus
    data object Sending : UploadStatus
    data class Uploading(val progress: Float) : UploadStatus
    data object Completed : UploadStatus
}

// ItemEnqueued (Sending) travels on another flow than the steps, so a step can land after it; COMPLETE is per video.
internal fun processingStatus(current: UploadStatus?, phase: VideoProcessingPhase, progress: Float): UploadStatus? = when {
    phase == VideoProcessingPhase.COMPLETE -> null
    current is UploadStatus.Sending || current is UploadStatus.Uploading || current is UploadStatus.Completed -> null
    else -> UploadStatus.Processing(progress, phase)
}

@Immutable
data class DecryptedFileKey(
    val fileId: Uuid,
    val payloadKey: String,
    /** The picture of the document's first page drawn from the copy, not the copy itself. */
    val firstPage: Boolean = false,
)

@Immutable
sealed interface ConversationListContentState {
    data object Loading : ConversationListContentState
    data object Empty : ConversationListContentState
    data class EmptySearch(val query: String) : ConversationListContentState
    data class Items(val list: ImmutableList<ConversationListContentModel>) :
        ConversationListContentState
}

@Immutable
sealed interface ConversationListContentModel {
    data class Conversation(val conversation: EnrichedConversationUiModel) : ConversationListContentModel
    data class Message(val message: MessageUiModel) : ConversationListContentModel
    data class Header(val resource: StringResource) : ConversationListContentModel
}

enum class MessageClusterPosition {
    ALONE,
    START,
    MIDDLE,
    END,
}

@Immutable
sealed class MessageListContentModel(val id: String) {
    data object Header : MessageListContentModel("header")
    data class Section(val date: LocalDate) : MessageListContentModel(date.toString())
    data class System(
        val text: String,
        val userDate: Instant,
        val index: Int,
        val emergencyLocate: EmergencyLocateNotice? = null,
    ) : MessageListContentModel("system-$index")

    /** One status line for moments in a row by one sharer; keyed by the first so the row survives the run growing. */
    data class Moment(
        val messageIds: List<Uuid>,
        val sharer: OdinId?,
        val sharerName: String,
        val sharedByYou: Boolean,
        val userDate: Instant,
        /** Newest first, at most three. */
        val thumbnails: List<MomentThumbnail> = emptyList(),
    ) : MessageListContentModel("moment-${messageIds.first()}")
    data class Message(
        val message: MessageUiModel,
        val clusterPosition: MessageClusterPosition = MessageClusterPosition.ALONE,
    // Only the id: the pending placeholder, the outbox row and every server version of one message
    // must share a LazyColumn key, or each hand-off re-creates the row and replays animateItem.
    ) : MessageListContentModel(message.id.toString())

    data object UnreadSeparator : MessageListContentModel("unread-separator")

    /** Spinner row at the top of the list while older messages are loading. */
    data object LoadingOlder : MessageListContentModel("loading-older")

    /** Row at the top of the list when local history is exhausted but the server may
     *  hold older messages: a spinner while they load, why when that failed. */
    data object LoadServerHistory : MessageListContentModel("load-server-history")

    /** Spinner row at the bottom of the list while newer messages are loading. */
    data object LoadingNewer : MessageListContentModel("loading-newer")
}

@Immutable
data class RecipientGroupModel(
    val recipientType: RecipientType,
    val recipients: List<RecipientModel>
)

enum class RecipientType {
    You,
    Recents,
    Contacts,
    Groups
}

@Immutable
sealed class RecipientModel(val name: String) {
    data class Conversation(val conversation: EnrichedConversationUiModel) : RecipientModel(conversation.getDisplayName())
    data class Contact(val contact: ContactUiModel) : RecipientModel(contact.name)
}

fun RecipientModel.label(youLabel: String): String = when (this) {
    is RecipientModel.Contact -> name
    is RecipientModel.Conversation -> conversation.getDisplayName(youLabel)
}

/** The chat [recipient] stands for; a contact's 1:1 chat is created when it has none. */
suspend fun ConversationService.conversationIdFor(recipient: RecipientModel): Uuid = when (recipient) {
    is RecipientModel.Contact -> oneOnOneConversationId(recipient.contact.odinId)
    is RecipientModel.Conversation -> recipient.conversation.conversation.id
}

@Immutable
sealed interface FullScreenOverlay {

    /** Read-only views of a message that already exists in the conversation. */
    sealed interface MediaViewer : FullScreenOverlay

    data class ViewMessageData(
        val messageId: Uuid,
        val title: String,
        val userDate: Instant,
        val content: String,
        val fileId: Uuid,
        val driveId: Uuid,
        val payloads: List<PayloadDescriptor>,
        val keyHeader: KeyHeader,
        val selectedPayloadKey: String,
        /** False for a public feed post: plaintext payloads, no per-payload IV. */
        val isEncrypted: Boolean = true,
        val peer: PeerFileRef? = null,
        /** A Live or motion photo's clip payload, by its still's payload key: played when the photo opens. */
        val motionClips: Map<String, PayloadDescriptor> = emptyMap(),
    ) : FullScreenOverlay.MediaViewer

    data class AttachmentData(
        val selected: Uuid,
        val conversationTitle: String,
        val conversationId: Uuid,
        val attachments: List<AttachmentPendingFile>,
        /**
         * Attachment ids whose background removal is currently running. The editor's
         * "Remove background" tool shows a spinner and disables itself for these, so the
         * multi-hundred-ms (first call: model download / warm-up) on-device segmentation
         * pass doesn't read as a dead button. Keyed by id so the spinner follows the
         * specific image across pager swipes. Added/removed (in a `finally`) by
         * [AttachmentHandler.handleRemoveBackground].
         */
        val processingAttachmentIds: Set<Uuid> = emptySet(),
    ) : FullScreenOverlay

    /** A received view-once item: the media, its optional caption, and who sent it when, since the thread can't be scrolled back to check. */
    @Immutable
    data class ViewOnceViewer(
        val messageId: Uuid,
        val conversationId: Uuid,
        val fileId: Uuid,
        val payload: PayloadDescriptor,
        val keyHeader: KeyHeader,
        /** [id.homebase.chat.viewonce.ViewOnceDescriptor.KIND_IMAGE] or KIND_VIDEO. */
        val kind: String,
        /** Shown only inside the viewer, as the last thing read from the descriptor. */
        val caption: String? = null,
        val senderName: String? = null,
        val sentAt: Instant? = null,
    ) : FullScreenOverlay.MediaViewer

    @Immutable
    data class VideoPlayerData(
        val fileId: Uuid,
        val driveId: Uuid,
        val payloadKey: String,
        val keyHeader: KeyHeader,
        val payload: PayloadDescriptor,
        val localFilePath: String? = null,
        val uploadMessageId: Uuid? = null,
        /** False for a public feed post: plaintext payload, no per-payload IV. */
        val isEncrypted: Boolean = true,
        val peer: PeerFileRef? = null,
        /** Where the decrypted MP4 temp goes; view-once keeps its own so the startup sweep can reap it. */
        val scratchSub: String = AppCacheDirs.EXPORT,
        /** The chat message holding the video, for the viewer's Share and Forward. */
        val messageId: Uuid? = null,
        /** The viewer's top bar: who sent or posted it, and when. */
        val title: String = "",
        val userDate: Instant? = null,
        val caption: String = "",
    ) : FullScreenOverlay.MediaViewer

    @Immutable
    data class FilePreviewData(
        val messageId: Uuid,
        val fileId: Uuid,
        val files: List<PreviewFile>,
        /** The one of [files] it opens on. */
        val payloadKey: String,
        val userDate: Instant,
        /** Those of several [files] that couldn't be fetched; a lone file closes the viewer instead. */
        val failedKeys: Set<String> = emptySet(),
        /** The one it last came to rest on: another layout's viewer picks up from it. */
        val reachedKey: String = payloadKey,
    ) : FullScreenOverlay.MediaViewer
}

internal fun MessageListUiState.messageById(id: Uuid): MessageUiModel? = messages.firstNotNullOfOrNull {
    (it as? MessageListContentModel.Message)?.message?.takeIf { m -> m.id == id }
}

internal fun MessageListUiState.lastEditableMessage(): MessageUiModel? {
    // A window paged into history doesn't hold the newest messages, so its last one isn't the last sent.
    if (isEditingMessageId != null || hasNewerMessages) return null
    val self = ownerSession?.odinId ?: return null
    return messages.asReversed().firstNotNullOfOrNull { item ->
        (item as? MessageListContentModel.Message)?.message?.takeIf {
            // With no server version tag, an edit only lands by amending a still-queued create.
            it.isEditableBy(self) && !it.isDeleted && (it.versionTag != Uuid.NIL || it.isPendingSend)
        }
    }
}

/**
 * Leaving a conversation drops only the read-only viewers: [FullScreenOverlay.AttachmentData]
 * is the composer editor, whose picked files and crop/draw/trim edits exist nowhere else and
 * would be destroyed with no way to get them back.
 */
internal fun MessageListUiState.closeMediaViewer(): MessageListUiState =
    if (fullScreenOverlay is FullScreenOverlay.MediaViewer) copy(fullScreenOverlay = null) else this

/**
 * A viewer rendered inside the messages pane only covers that pane, so on a two-pane layout it
 * has to be lifted above the scaffold to own the window. On a single-pane layout the pane already
 * is the window, and staying there keeps the thumbnail→fullscreen shared-element transition.
 */
internal fun MessageListUiState.hoistedMediaViewer(
    isExpandedLayout: Boolean,
): FullScreenOverlay.MediaViewer? =
    if (isExpandedLayout) fullScreenOverlay as? FullScreenOverlay.MediaViewer else null

/** The composer's attachment editor, lifted over both panes of a two-pane layout like [hoistedMediaViewer]. */
internal fun MessageListUiState.hoistedAttachmentEditor(
    isExpandedLayout: Boolean,
): FullScreenOverlay.AttachmentData? =
    if (isExpandedLayout) (fullScreenOverlay as? FullScreenOverlay.AttachmentData)?.takeUnless { it.isChatListCapture } else null

sealed class AttachmentPendingFile(val attachmentId: Uuid) {
    /**
     * @param metadata EXIF / image-file metadata, populated asynchronously after
     *   the picker callback. Null until the read finishes (or the read fails).
     * @param includeLocation Per-image opt-in for embedding GPS coordinates in the
     *   eventual post. Date / camera / dimensions always travel when known —
     *   only the privacy-sensitive bit is gated. Defaults false.
     * @param forceSticker Per-image opt-in to send as a sticker (transparent
     *   cut-out render), threaded into [id.homebase.chat.services.builder.AttachmentInput.forceSticker]
     *   at send time so it skips the auto alpha probe. Set true by the
     *   background-remover tool so intent survives a re-encode that flattens
     *   fringe alpha; also the carrier for the manual "Send as sticker" toggle.
     *   Ephemeral editor state, like [includeLocation]. Defaults false.
     */
    data class FileImage(
        val id: Uuid,
        val file: PlatformFile,
        val metadata: ImageMetadata? = null,
        val includeLocation: Boolean = false,
        /**
         * Force this image to be sent as a sticker (transparent cut-out render),
         * bypassing the automatic alpha probe. Set when re-staging a saved sticker
         * from the tray; threaded into [AttachmentInput.forceSticker] at send time.
         */
        val forceSticker: Boolean = false,
        /** See [File.sourceContentType]. */
        val sourceContentType: String? = null,
    ) : AttachmentPendingFile(id)
    data class FileVideo(
        val id: Uuid,
        val file: PlatformFile,
        // Real source filename (with extension) for when [file]'s own name is uninformative — e.g.
        // an iOS quick-switch gallery pick whose PlatformFile path is a bare PHAsset localIdentifier
        // ("<uuid>/L0/001", no extension). Used at send time to resolve the video content-type and
        // display name; null falls back to file.name. Without it the content-type resolves to
        // application/octet-stream and the video is uploaded as a generic file instead of routing
        // through the video pipeline (the "quick-switch video sends as a file" bug).
        val sourceFileName: String? = null,
        val thumbnailBytes: ByteArray? = null,
        val durationMs: Long? = null,
        val trimStartMs: Long? = null,
        val trimEndMs: Long? = null,
        // okio-readable path for the decoder/player. On web this is the materialized okio path
        // (a browser-picked PlatformFile has no path, so file.toString() isn't readable); on
        // native it equals file.toString(). Populated by AttachmentHandler.extractThumbnailAsync.
        val playablePath: String? = null,
        /** See [File.sourceContentType]. */
        val sourceContentType: String? = null,
    ) : AttachmentPendingFile(id)
    data class File(
        val id: Uuid,
        val file: PlatformFile,
        // Content type read from the ORIGINAL picked handle (see PlatformFile.contentType),
        // before the pick-time sandbox copy dropped it. [file] here is that copy: a plain file whose
        // type can only come from its name, and Android's photo picker vends extension-less names
        // ("photopicker-1000022602") that resolve to application/octet-stream — which ships the
        // message as a thumbnail-less generic file chip (#1149). Null falls back to resolving from
        // [file] (share-received / already-local files, whose names carry extensions).
        val sourceContentType: String? = null,
    ) : AttachmentPendingFile(id)
    data class Gallery(
        val id: Uuid,
        val image: GalleryImage,
        /** See [FileImage.forceSticker]. */
        val forceSticker: Boolean = false,
    ) : AttachmentPendingFile(id)
    data class Audio(val id: Uuid, val audioFile: PlatformFile, val waveformFile: PlatformFile?, val lengthSeconds: Int) : AttachmentPendingFile(id)
}


/** The content type the send gives this item. */
internal fun AttachmentPendingFile.sendContentType(): String = when (this) {
    is AttachmentPendingFile.File -> sourceContentType ?: file.contentType()
    is AttachmentPendingFile.FileImage -> sourceContentType ?: file.contentType()
    is AttachmentPendingFile.FileVideo -> sourceContentType ?: resolveContentType(
        fileName = sourceFileName ?: file.name,
        platformMimeType = file.mimeType()?.toString(),
    )
    is AttachmentPendingFile.Gallery -> resolveContentType(
        fileName = image.fileName,
        platformMimeType = image.file.mimeType()?.toString(),
    )
    // Our recorder named it; Android's MIME table calls .m4a audio/mpeg (UPLOADS.md 3.1).
    is AttachmentPendingFile.Audio -> detectContentTypeFromExtensionOrHint(audioFile.name)
}

internal val AttachmentPendingFile.sendsAsSticker: Boolean
    get() = (this as? AttachmentPendingFile.FileImage)?.forceSticker ?: (this as? AttachmentPendingFile.Gallery)?.forceSticker ?: false

@Immutable
data class RecordingData(
    val path: String,
    val conversationId: Uuid,
    val isProcessing: Boolean = false,
    val startFailed: Boolean = false,
)