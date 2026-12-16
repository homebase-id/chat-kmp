package id.homebase.chat.conversationlist

import co.touchlab.kermit.Logger
import com.mohamedrejeb.richeditor.model.RichTextState
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.SourceUnavailableException
import id.homebase.api.image.ImageUtils
import id.homebase.api.image.aspectRatio
import id.homebase.api.image.readImageSize
import id.homebase.api.util.isBlobUrl
import id.homebase.api.util.truncateToCodePoints
import id.homebase.chat.contactcard.SharedVCardDetector
import id.homebase.chat.contactcard.VCardDescriptorFactory
import id.homebase.chat.conversationlist.ConversationListUiDialog.DeleteMessage
import id.homebase.chat.conversationlist.ConversationListUiDialog.DiscardDraft
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowErrorMessage
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowInfoMessage
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.groodle.GroodleVote
import id.homebase.chat.poll.PollVote
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.ChatMessageStream
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.LocalAttachmentContext
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.services.builder.withReadableImages
import id.homebase.upload.PayloadBundle
import id.homebase.chat.services.MAX_REACTIONS_PER_USER_PER_MESSAGE
import id.homebase.chat.services.ReplyContext
import id.homebase.chat.services.ReplyPreview
import id.homebase.chat.viewonce.sendAttachmentsMessage
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.builder.MessageAttachmentBuilder
import id.homebase.chat.services.builder.toImageAttachmentInput
import id.homebase.chat.services.convo.ConversationService
import id.homebase.core.contacts.ContactService
import id.homebase.chat.services.builder.LocationPreviewPayloadBuilder
import id.homebase.chat.services.renderer.LinkPreviewRenderer
import id.homebase.chat.services.renderer.LocationPreviewRenderer
import id.homebase.chat.services.renderer.PayloadRenderer
import id.homebase.chat.services.renderer.toCombinedPayloadBundle
import id.homebase.chat.services.renderer.toMessageDataType
import id.homebase.chat.widget.quotedGalleryItem
import id.homebase.chat.widget.replyQuoteConversationMediaPayloads
import id.homebase.api.client.drives.files.reactions.ToggleReactionResultType
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.core.emoji.EmojiNormalization.distinctByEmoji
import id.homebase.core.settings.SendQualityApp
import id.homebase.core.settings.UserPreferences
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.SharedContentDescriptor
import id.homebase.core.share.allTargetConversationIds
import id.homebase.core.share.hasSendableContent
import id.homebase.core.share.resolveMessageBody
import id.homebase.core.util.applyMarkDownContent
import id.homebase.core.util.toMessageMarkdown
import id.homebase.core.widget.ReactionDisplayItem
import id.homebase.chat.moments.MomentPointer
import id.homebase.chat.moments.ConversationMoments
import id.homebase.chat.moments.MomentMarkResult
import id.homebase.chat.moments.MomentPick
import id.homebase.chat.moments.looksLike
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.chat.moments.MomentShareOutcome
import id.homebase.chat.moments.MomentSharePart
import id.homebase.api.image.ImageSize
import id.homebase.resources.chat_error_moment_marks_partial
import id.homebase.resources.chat_error_moment_share_partial
import id.homebase.chat.moments.shareOrMarkMoment
import id.homebase.resources.chat_error_moment_share
import id.homebase.resources.chat_moment_already
import id.homebase.resources.chat_moment_shared
import id.homebase.resources.MR
import id.homebase.resources.chat_error_attachment_unavailable
import id.homebase.resources.chat_error_delete_message_everyone
import id.homebase.resources.chat_error_delete_message_me
import id.homebase.resources.chat_error_edit_message
import id.homebase.resources.chat_error_mark_read
import id.homebase.resources.chat_error_open_forward_sheet
import id.homebase.resources.chat_error_send_files
import id.homebase.resources.chat_error_send_forward
import id.homebase.resources.chat_error_send_message
import id.homebase.resources.chat_error_send_reply
import id.homebase.resources.chat_error_send_shared_content
import id.homebase.resources.chat_error_shared_content_unreadable
import id.homebase.resources.chat_error_shared_file_unavailable
import id.homebase.resources.chat_error_toggle_reaction
import id.homebase.resources.chat_message_forwarded
import id.homebase.resources.chat_send_to_sent
import id.homebase.resources.chat_reactions_limit_reached
import io.github.vinceglb.filekit.name
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid
import id.homebase.core.files.toUploadPath

private const val TAG = "ConversationListViewModel"

private val PLACEHOLDER_SIZE_WAIT = 150.milliseconds

/**
 * Whether the composer should send, given the SERIALIZED markdown body it would actually send
 * ([RichTextState.toMarkdown]) and the staged renderers. Gating on the serialized body — not the
 * editor's `annotatedString` — is the fix for #1104: a typed/pasted URL can momentarily serialize
 * to blank while the annotated text is still non-blank, and the old split (gate on `annotatedString`,
 * send `toMarkdown()`) let that blank slip through as an empty message on both sides. A link preview
 * is auto-detected from a typed URL and doesn't by itself justify a send; any other renderer
 * (location, contact, …) is user-initiated and does.
 */
internal fun shouldSendComposerMessage(
    markdownBody: String,
    payloadRenderers: List<PayloadRenderer>,
): Boolean {
    val hasUserInitiatedAttachment = payloadRenderers.any { it !is LinkPreviewRenderer }
    return markdownBody.isNotBlank() || hasUserInitiatedAttachment
}

/**
 * Blank the composer BEFORE awaiting [send] — [content] already holds the body — so the
 * conversation's idle draft debounce can never observe the just-sent text and persist it as a
 * synced draft while the send is still in flight (#1492). Puts it back if the send throws, unless
 * the user has meanwhile typed something else, so a failed send still leaves the text to retry.
 */
internal suspend fun RichTextState.clearedForSend(content: String, send: suspend () -> Unit) {
    clear()
    try {
        send()
    } catch (e: Throwable) {
        if (e !is CancellationException && annotatedString.isBlank()) applyMarkDownContent(content)
        throw e
    }
}

private val PLACEHOLDER_HANDOFF_TIMEOUT = 5.seconds

// Dropping the placeholder on send() return left its key missing for a few frames, stranding a ghost row.
internal suspend fun MutableStateFlow<MessageListUiState>.sendUnderPlaceholder(
    messageId: Uuid,
    awaitHandoff: Boolean = true,
    send: suspend () -> Unit,
) {
    try {
        send()
    } catch (e: Throwable) {
        update { it.withoutPendingSend(messageId, clearProgress = true) }
        throw e
    }
    if (awaitHandoff) {
        withTimeoutOrNull(PLACEHOLDER_HANDOFF_TIMEOUT) {
            first { state ->
                state.hasNewerMessages ||
                    state.messages.any { it is MessageListContentModel.Message && it.message.id == messageId }
            }
        }
    }
    update { it.withoutPendingSend(messageId, clearProgress = false) }
}

// Placeholders are per conversation but registered up front, so every target shows one the moment Send lands.
internal suspend fun MutableStateFlow<MessageListUiState>.sendSharedFilesToTargets(
    targets: List<Uuid>,
    visibleConversationId: Uuid,
    text: String,
    attachmentCount: Int,
    sentAt: Instant,
    send: suspend (messageId: Uuid, conversationId: Uuid) -> Unit,
) {
    val ids = targets.associateWith { Uuid.random() }
    update { state ->
        ids.entries.fold(state) { acc, (conversationId, messageId) ->
            acc.withPendingSend(
                PendingOutgoingMessage(
                    id = messageId,
                    conversationId = conversationId,
                    text = text,
                    attachmentCount = attachmentCount,
                    sentAt = sentAt,
                )
            )
        }
    }
    var failure: Throwable? = null
    for ((conversationId, messageId) in ids) {
        try {
            sendUnderPlaceholder(messageId, awaitHandoff = conversationId == visibleConversationId) {
                send(messageId, conversationId)
            }
        } catch (e: CancellationException) {
            ids.values.forEach { id -> update { it.withoutPendingSend(id, clearProgress = true) } }
            throw e
        } catch (e: Throwable) {
            if (failure == null) failure = e
        }
    }
    failure?.let { throw it }
}

// The visible chat goes first; a failed target doesn't stop the rest, and the first failure is rethrown.
internal suspend fun sendToEveryTarget(
    targets: List<Uuid>,
    visibleConversationId: Uuid,
    send: suspend (conversationId: Uuid) -> Unit,
) {
    var failure: Throwable? = null
    for (target in targets.sortedBy { it != visibleConversationId }) {
        try {
            send(target)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (failure == null) failure = e
        }
    }
    failure?.let { throw it }
}

/**
 * Handles message-action arms (send / edit / delete / react / scroll-to /
 * mark-as-read / forward / reply / battle-dice / reaction-details) extracted
 * from `ConversationListViewModel.onAction`.
 *
 * Owns [pendingMessageId] (the in-flight outgoing-message uniqueId) and the
 * sender helpers ([addMessageWithFiles] in particular) that
 * [AttachmentHandler.handleStopRecording] reaches into for the audio-send
 * path. The VM's `selectConversation` calls [processPendingSharedContent].
 *
 * Behavior is byte-identical to the previous in-VM implementation; the move
 * is purely structural — see PR 4b-2 in `lucky-chasing-valley.md` for context.
 */
internal class MessageActionsHandler(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<ConversationListUiState>,
    private val messagesUiState: MutableStateFlow<MessageListUiState>,
    private val messageInputTextState: RichTextState,
    private val chatMessageStream: ChatMessageStream,
    private val chatMessageSenderService: ChatMessageSenderService,
    private val chatMessageActionService: ChatMessageActionService,
    private val conversationService: ConversationService,
    private val contactService: ContactService,
    private val fileOperationsProvider: FileOperationsProvider,
    private val localVideoContextStore: LocalAttachmentContextStore,
    private val shareContentProcessor: ShareContentProcessor,
    private val vCardDescriptorFactory: VCardDescriptorFactory,
    private val userPreferences: UserPreferences,
    private val sendEvent: (ConversationListUiEvent) -> Unit,
    private val dispatch: (ConversationListUiAction) -> Unit,
    private val ensureThumbnail: suspend (AttachmentPendingFile.FileVideo) -> AttachmentPendingFile.FileVideo,
    private val markMomentForShare: suspend (
        MomentPointer,
        description: String?,
        moments: ConversationMoments?,
        onSending: suspend (messageId: Uuid) -> Unit,
    ) -> MomentMarkResult,
    private val momentConfirmations: MomentSendConfirmations,
) {

    /**
     * Tracks the uniqueId of an in-flight outgoing message so the message-stream
     * collector in CLVM can clear its anchor reference once the message lands
     * locally. VM's loadMessagesForConversation reads/clears this; handler arms
     * write it on send.
     */
    internal var pendingMessageId: Uuid? = null

    fun handleSendMessage(action: ConversationListUiAction.SendMessage) {
        // Send the NORMALIZED serialized body. toMessageMarkdown() strips richeditor's `<br>`
        // empty-paragraph artifacts (a stray blank line round-trips to `"\n<br>"`, a link with an
        // empty line above it to `"\n<br>\n<url>"`). Gating on annotatedString, or sending raw
        // toMarkdown() which keeps the `<br>`, sent a blank/`<br>` message on both sides (#1104).
        val content = messageInputTextState.toMessageMarkdown()
        if (shouldSendComposerMessage(content, action.payloadRenderers)) {
            messagesUiState.update { it.copy(isSendingMessage = true) }
            val replyTo = messagesUiState.value.replyToMessage
            if (replyTo != null) {
                replyToMessage(
                    conversationId = action.conversationId,
                    replyTo = replyTo,
                    replyToPayloadKey = messagesUiState.value.replyToPayloadKey,
                    content = content,
                    payloadRenderers = action.payloadRenderers,
                )
            } else {
                addMessage(
                    conversationId = action.conversationId,
                    content = content,
                    payloadRenderers = action.payloadRenderers,
                )
            }
        }
    }

    fun handleEditMessage(action: ConversationListUiAction.EditMessage) {
        scope.launch {
            try {
                if (!action.ignoreDraft && messageInputTextState.annotatedString.isNotBlank()) {
                    uiState.update {
                        it.copy(
                            uiDialog = DiscardDraft(action.messageId, action.versionTag)
                        )
                    }
                    return@launch
                }

                chatMessageStream.getMessage(action.messageId)?.let { message ->
                    messagesUiState.update {
                        it.copy(
                            isEditingMessageId = action.messageId,
                            isEditingVersionTag = action.versionTag,
                            replyToMessage = null,
                            replyToPayloadKey = null,
                        )
                    }
                    messageInputTextState.applyMarkDownContent(message.content)
                }
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = "ConversationListViewModel") {
                    "Failed to edit message: ${e.message}"
                }
                sendEvent(
                    ShowErrorMessage(
                        MR.string.chat_error_edit_message,
                        e.message ?: "",
                    )
                )
            }
        }
    }

    fun handleEditMessageSave() {
        messagesUiState.update { it.copy(isSendingMessage = true) }
        messagesUiState.value.isEditingMessageId?.let { messageId ->
            editMessage(
                messageId = messageId,
                versionTag = messagesUiState.value.isEditingVersionTag ?: Uuid.NIL,
                // Normalize like the send path so an edit can't reintroduce a `<br>` artifact (#1104).
                content = messageInputTextState.toMessageMarkdown(),
            )
        }
    }

    fun handleCancelEditMessage() {
        messageInputTextState.clear()
        messagesUiState.update {
            it.copy(
                isEditingMessageId = null,
                isEditingVersionTag = null
            )
        }
    }

    /**
     * Clear this conversation's persisted draft (#1122) so a sent message never leaves a stale
     * synced draft behind on this or another device. The composer itself is already blank on the
     * text paths — [clearedForSend] blanks it before the send is awaited (#1492) — but the
     * attachment path still calls this to blank it.
     */
    private fun clearComposerDraft(conversationId: Uuid) {
        messageInputTextState.clear()
        scope.launch { conversationService.clearLocalDraft(conversationId) }
    }

    fun handleDeleteMessage(action: ConversationListUiAction.DeleteMessage) {
        val messages = messagesUiState.value.messages.mapNotNull {
            if (it is MessageListContentModel.Message) it.message else null
        }
        val message = messages.firstOrNull { it.id == action.messageId } ?: return
        val isCurrentUserMessage =
            message.originalAuthor?.domainName == uiState.value.ownerSession?.odinId?.domainName
        val isWithSelf =
            message.conversationId == ChatProtocol.ConversationWithYourselfId
        uiState.update {
            it.copy(
                uiDialog = DeleteMessage(
                    messageId = action.messageId,
                    allowDeleteForEveryone = isCurrentUserMessage && !isWithSelf
                )
            )
        }
    }

    fun handleClearHighlightedMessage() {
        messagesUiState.update { it.copy(highlightedMessageId = null) }
    }

    /**
     * Tap on the inline reply-preview that's pinned above a message bubble.
     * For an Event target we want to open the detail dialog directly (the
     * user's intent is "show me that event", not "scroll me to it"); for any
     * other content kind we keep today's scroll-to-message behavior.
     *
     * Resolution path: [ChatMessageStream.getMessage] short-circuits to the
     * paginated in-memory window first and falls through to a single
     * `selectHomebaseFileByUnique` DB read on miss — so the Event-out-of-window
     * case still works without scrolling history into view.
     */
    fun handleOpenReplyTarget(action: ConversationListUiAction.OpenReplyTarget) {
        scope.launch {
            try {
                val target = chatMessageStream.getMessage(action.messageId)
                val event = target?.messageContent as? MessageContent.Event
                val descriptor = event?.descriptor
                if (target != null && descriptor != null) {
                    messagesUiState.update {
                        it.copy(
                            replyTargetEventDetail = ReplyTargetEventDetail(
                                descriptor = descriptor,
                                messageId = target.id,
                                conversationId = target.conversationId,
                                ownReactions = target.ownReactions,
                                reactionSummary = target.reactionPreview,
                                organizer = target.originalAuthor,
                            )
                        )
                    }
                } else if (target?.quotedGalleryItem(action.payloadKey) != null) {
                    dispatch(ConversationListUiAction.MediaClicked(target, action.payloadKey!!))
                } else {
                    dispatch(ConversationListUiAction.ScrollToMessageId(action.messageId))
                }
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) {
                    "Failed to open reply target ${action.messageId}: ${e.message}"
                }
                dispatch(ConversationListUiAction.ScrollToMessageId(action.messageId))
            }
        }
    }

    fun handleDismissEventDetailFromReply() {
        messagesUiState.update { it.copy(replyTargetEventDetail = null) }
    }

    fun handleDeleteMessageForEveryone(action: ConversationListUiAction.DeleteMessageForEveryone) {
        scope.launch {
            try {
                chatMessageActionService.deleteMessage(
                    action.messageId, deleteForEveryone = true
                )
            } catch (e: Exception) {
                sendEvent(
                    ShowErrorMessage(
                        MR.string.chat_error_delete_message_everyone,
                        e.message ?: "",
                    )
                )
            }
        }
    }

    fun handleDeleteMessageForMe(action: ConversationListUiAction.DeleteMessageForMe) {
        scope.launch {
            try {
                chatMessageActionService.deleteMessage(
                    action.messageId, deleteForEveryone = false
                )
            } catch (e: Exception) {
                sendEvent(
                    ShowErrorMessage(
                        MR.string.chat_error_delete_message_me,
                        e.message ?: "",
                    )
                )
            }
        }
    }

    fun handleMarkAsRead(action: ConversationListUiAction.MarkAsRead) {
        scope.launch {
            try {
                if (action.messages == null) {
                    chatMessageActionService.markAllAsRead(action.conversationId)
                } else {
                    chatMessageActionService.markAsReadByFiles(
                        action.conversationId,
                        action.messages
                    )
                }
            } catch (e: Exception) {
                sendEvent(
                    ShowErrorMessage(
                        MR.string.chat_error_mark_read,
                        e.message ?: "",
                    )
                )
            }
        }
    }

    fun handleToggleReaction(action: ConversationListUiAction.ToggleReaction) {
        scope.launch {
            if (action.reaction.isEmpty()) return@launch

            // Mirror the server-side cap of MAX_REACTIONS_PER_USER_PER_MESSAGE
            // distinct reactions per user per message. Adding past the cap is
            // a 400 (UnhandledScenario / "Too many Reactions") at upload, so
            // block it before we optimistically write or hit the outbox.
            // Removes (toggling an emoji the user already has) are always
            // allowed.
            var targetMessage: MessageUiModel? = null
            for (item in messagesUiState.value.messages) {
                if (item is MessageListContentModel.Message &&
                    item.message.id == action.messageId
                ) {
                    targetMessage = item.message
                    break
                }
            }
            if (targetMessage != null) {
                // ownReactions holds bare emoji (decoded by
                // ChatMessageStream from the wire's
                // `{"emoji":"X"}`); compare directly so removes
                // at the cap aren't misread as adds.
                val alreadyHasIt = action.reaction in targetMessage.ownReactions
                if (!alreadyHasIt &&
                    targetMessage.ownReactions.size >= MAX_REACTIONS_PER_USER_PER_MESSAGE
                ) {
                    sendEvent(ShowInfoMessage(MR.string.chat_reactions_limit_reached))
                    return@launch
                }
            }

            val previousReactions = messagesUiState.value.messageReactions
            try {
                messagesUiState.update { state ->
                    if (state.reactionDetailsMessageId != action.messageId) {
                        return@update state
                    }
                    val ownerSession = state.ownerSession
                        ?: return@update state
                    val ownerOdinId = ownerSession.odinId.domainName
                    val current = state.messageReactions ?: emptyList()
                    val hasReaction = current.any {
                        it.odinId == ownerOdinId && it.emoji == action.reaction
                    }
                    val updated = if (hasReaction) {
                        current.filterNot {
                            it.odinId == ownerOdinId && it.emoji == action.reaction
                        }
                    } else {
                        current + ReactionDisplayItem(
                            odinId = ownerOdinId,
                            displayName = ownerSession.displayName ?: ownerOdinId,
                            emoji = action.reaction,
                        )
                    }
                    if (updated.isEmpty()) {
                        state.copy(
                            messageReactions = null,
                            reactionDetailsMessageId = null,
                        )
                    } else {
                        state.copy(messageReactions = updated)
                    }
                }

                val result = chatMessageActionService.toggleReaction(
                    action.conversationId,
                    action.messageId,
                    action.reaction
                )

                // Only promote to the top of the quick-react popup when this
                // toggle ADDED the reaction. A remove must not bump the just-
                // removed emoji to the front of the user's preferred list.
                if (result.resultType == ToggleReactionResultType.Added) {
                    val promoted = (listOf(action.reaction) +
                        messagesUiState.value.userDefaultReactions)
                        .distinctByEmoji()
                        .toPersistentList()
                    messagesUiState.update {
                        it.copy(userDefaultReactions = promoted)
                    }
                    userPreferences.preferredUserReactions = promoted.take(6)
                }

                // Auto-unpin (#887): a vote IS a reaction, so once the user has
                // answered an auto-pinned Poll/Groodle, drop it from their pinned
                // bar (synced). Best-effort, after the toggle's optimistic write.
                maybeUnpinAnsweredVote(action.messageId)
            } catch (e: Exception) {
                messagesUiState.update { it.copy(messageReactions = previousReactions) }
                sendEvent(
                    ShowErrorMessage(
                        MR.string.chat_error_toggle_reaction,
                        e.message ?: "",
                    )
                )
            }
        }
    }

    /**
     * If [messageId] is an auto-pinned Poll/Groodle the current user has now
     * answered (any option/slot), unpin it (synced). Reads the post-toggle message
     * so the just-cast vote is included. Answered = ownVotes/myVotes non-empty.
     */
    private suspend fun maybeUnpinAnsweredVote(messageId: Uuid) {
        val message = chatMessageStream.getMessage(messageId) ?: return
        if (!message.isPinned) return
        if (message.isManuallyPinned) return // a deliberate pin is sticky, even once answered
        val answered = when (val content = message.messageContent) {
            is MessageContent.Poll -> content.descriptor?.let {
                PollVote.ownVotes(message.ownReactions, it.options.size).isNotEmpty()
            } ?: false
            is MessageContent.Groodle -> content.descriptor?.let {
                GroodleVote.myVotes(message.ownReactions, it.slots.size, it.allowMaybe).isNotEmpty()
            } ?: false
            else -> false
        }
        if (answered) chatMessageActionService.unpinMessage(messageId)
    }

    fun handleSendFile(action: ConversationListUiAction.SendFile) {
        messagesUiState.update { it.copy(scrollPosition = null, isSendingMessage = true) }
        // View-once headers carry no reply; leaving replyTo null keeps the quote in the composer instead of dropping it silently.
        val replyTo = messagesUiState.value.replyToMessage.takeUnless { action.viewOnce }

        addMessageWithFiles(
            conversationId = action.conversationId,
            content = action.message.trimEnd(),
            files = action.attachments,
            replyTo = replyTo,
            replyToPayloadKey = messagesUiState.value.replyToPayloadKey.takeIf { replyTo != null },
            viewOnce = action.viewOnce,
        )
        // Input is cleared inside addMessageWithFiles after
        // the send is successfully queued.
    }

    fun handleShareMoment(action: ConversationListUiAction.ShareMoment) {
        var started = false
        messagesUiState.update { state ->
            started = action.conversationId !in state.sharingMomentIn
            if (started) state.copy(sharingMomentIn = state.sharingMomentIn + action.conversationId) else state
        }
        if (!started) return
        val state = messagesUiState.value
        val loaded = state.messages.mapNotNull { (it as? MessageListContentModel.Message)?.message }
        val moments = state.moments?.takeIf { it.conversationId == action.conversationId }
        val self = uiState.value.ownerSession?.odinId
        scope.launch {
            try {
                val outcome = momentConfirmations.track(
                    MR.string.chat_moment_shared,
                    wentWell = { it is MomentShareOutcome.Shared },
                ) { onSending ->
                    try {
                        val files = action.attachments.map { if (it is AttachmentPendingFile.FileVideo) ensureThumbnail(it) else it }
                        fileOperationsProvider.withReadableImages(toAttachmentInputs(files)) { readable ->
                            chatMessageSenderService.shareOrMarkMoment(
                                conversationId = action.conversationId,
                                description = action.description.trimEnd(),
                                attachments = readable,
                                picks = momentPicks(files, readable),
                                loaded = loaded,
                                moments = moments,
                                self = self,
                                fileOperationsProvider = fileOperationsProvider,
                                quality = action.quality,
                                mark = { pointer, description -> markMomentForShare(pointer, description, moments, onSending) },
                                samePicture = { index, payload -> looksLikePick(files[index], readable[index], payload) },
                                onShared = { hashes ->
                                    messagesUiState.update { state ->
                                        val held = state.moments?.takeIf { it.conversationId == action.conversationId }
                                        if (held == null) state else state.copy(moments = held.withShared(hashes))
                                    }
                                },
                                onSending = onSending,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Logger.w(tag = TAG, throwable = e) { "Moment share failed in conversation=${action.conversationId}" }
                        MomentShareOutcome.Failed(e)
                    }
                }
                when {
                    outcome is MomentShareOutcome.Partial && outcome.failed == MomentSharePart.Share ->
                        keepUnsentInEditor(action, outcome.unsent.map { action.attachments[it].attachmentId }.toSet(), outcome.captionSent)
                    outcome is MomentShareOutcome.Shared || outcome is MomentShareOutcome.Partial -> closeSharedEditor(action)
                }
                outcome.event()?.let(sendEvent)
            } finally {
                messagesUiState.update { it.copy(sharingMomentIn = it.sharingMomentIn - action.conversationId) }
            }
        }
    }

    // Only the editor that shared closes, and only the caption it sent clears.
    private fun closeSharedEditor(action: ConversationListUiAction.ShareMoment) {
        var closed = false
        messagesUiState.update { state ->
            closed = state.isEditorOf(action)
            if (closed) state.copy(fullScreenOverlay = null) else state
        }
        if (closed && messageInputTextState.toMessageMarkdown() == action.description) clearComposerDraft(action.conversationId)
    }

    // The new photos failed while some marks went: the editor keeps what went nowhere, and the caption unless a mark took it.
    private fun keepUnsentInEditor(action: ConversationListUiAction.ShareMoment, unsentIds: Set<Uuid>, captionSent: Boolean) {
        var kept = false
        messagesUiState.update { state ->
            val editor = state.fullScreenOverlay as? FullScreenOverlay.AttachmentData
            kept = editor != null && state.isEditorOf(action)
            if (!kept || editor == null) state
            else state.copy(fullScreenOverlay = editor.copy(attachments = editor.attachments.filter { it.attachmentId in unsentIds }))
        }
        if (kept && captionSent && messageInputTextState.toMessageMarkdown() == action.description) clearComposerDraft(action.conversationId)
    }

    private fun MessageListUiState.isEditorOf(action: ConversationListUiAction.ShareMoment): Boolean {
        val editor = fullScreenOverlay as? FullScreenOverlay.AttachmentData ?: return false
        return editor.conversationId == action.conversationId &&
            editor.attachments.map { it.attachmentId } == action.attachments.map { it.attachmentId }
    }

    private suspend fun looksLikePick(file: AttachmentPendingFile, input: AttachmentInput, payload: PayloadDescriptor): Boolean {
        val preview = payload.previewThumbnail ?: return false
        return try {
            val picture = if (file is AttachmentPendingFile.FileVideo) file.thumbnailBytes ?: return false
            else fileOperationsProvider.readFileBytes(input.filePath)
            looksLike(picture, preview)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Logger.w(tag = TAG, throwable = e) { "Couldn't compare a pick with ${payload.key}; sharing it" }
            false
        }
    }

    // A share that went is said once the server has it (MomentSendConfirmations).
    private fun MomentShareOutcome.event(): ConversationListUiEvent? = when (this) {
        MomentShareOutcome.Shared -> null
        MomentShareOutcome.AlreadyMoment -> ShowInfoMessage(MR.string.chat_moment_already)
        is MomentShareOutcome.Partial -> ShowErrorMessage(
            when (failed) {
                MomentSharePart.Share -> MR.string.chat_error_moment_share_partial
                MomentSharePart.Marks -> MR.string.chat_error_moment_marks_partial
            },
            error.message ?: "",
        )
        is MomentShareOutcome.Failed ->
            if (error is SourceUnavailableException) ShowErrorMessage(MR.string.chat_error_attachment_unavailable)
            else ShowErrorMessage(MR.string.chat_error_moment_share, error.message ?: "")
    }

    // A video's shape comes from its poster: reading the file for it would cost more than the share saves.
    private suspend fun momentPicks(files: List<AttachmentPendingFile>, inputs: List<AttachmentInput>): List<MomentPick> =
        files.indices.map { i ->
            when (val file = files[i]) {
                is AttachmentPendingFile.FileVideo -> MomentPick(
                    hash = null,
                    isVideo = true,
                    size = file.thumbnailBytes?.let { bytes -> runCatching { ImageUtils.getNaturalSize(bytes) }.getOrNull() },
                    durationMs = file.durationMs,
                    edited = file.trimStartMs != null || file.trimEndMs != null,
                )
                else -> {
                    val isImage = inputs[i].contentType.startsWith("image/")
                    MomentPick(hash = null, isVideo = !isImage, size = if (isImage) uprightSize(inputs[i].filePath) else null)
                }
            }
        }

    fun handleReplyToMessage(action: ConversationListUiAction.ReplyToMessage) {
        messagesUiState.update { it.copy(replyToMessage = action.message, replyToPayloadKey = action.payloadKey) }
    }

    fun handleBattleDiceRoll(action: ConversationListUiAction.BattleDiceRoll) {
        messagesUiState.update { it.copy(battleTargetMessage = action.message) }
    }

    fun handleCancelBattleDiceRoll() {
        messagesUiState.update { it.copy(battleTargetMessage = null) }
    }

    fun handleForwardMessage(action: ConversationListUiAction.ForwardMessage) {
        scope.launch {
            try {
                val recipientGroups = recipientGroups(uiState.value.activeConversations, contactService.contacts.value)

                messagesUiState.update {
                    it.copy(
                        uiSheet = MessageListUiSheet.ForwardMessage(
                            message = action.message,
                            recipients = recipientGroups.toPersistentList(),
                            selectedRecipients = persistentListOf(),
                        )
                    )
                }
            } catch (e: Exception) {
                Logger.e("Failed to open forward message sheet", e)
                sendEvent(
                    ShowErrorMessage(
                        MR.string.chat_error_open_forward_sheet,
                        e.message ?: "",
                    )
                )
            }
        }
    }

    fun handleForwardMessageSelectRecipient(action: ConversationListUiAction.ForwardMessageSelectRecipient) {
        val updatedSheet =
            (messagesUiState.value.uiSheet as? MessageListUiSheet.ForwardMessage)?.let {
                if (it.selectedRecipients.contains(action.recipient)) {
                    val newSelected = it.selectedRecipients - action.recipient
                    it.copy(selectedRecipients = newSelected.toPersistentList())
                } else {
                    val newSelected = it.selectedRecipients + action.recipient
                    it.copy(selectedRecipients = newSelected.toPersistentList())
                }
            }
        messagesUiState.update { it.copy(uiSheet = updatedSheet) }
    }

    fun handleForwardMessageSend(action: ConversationListUiAction.ForwardMessageSend) {
        messagesUiState.update { it.copy(isSendingMessage = true) }
        scope.launch {
            try {
                val conversationIds = action.recipients.map { conversationIdFor(it) }
                chatMessageSenderService.forwardMessage(
                    sourceMessageUniqueId = action.message.id,
                    targetConversationIds = conversationIds
                )
                sendEvent(ShowInfoMessage(MR.string.chat_message_forwarded))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("Failed to send forward message", e)
                sendEvent(
                    ShowErrorMessage(
                        MR.string.chat_error_send_forward,
                        e.message ?: "",
                    )
                )
            } finally {
                messagesUiState.update { it.copy(isSendingMessage = false) }
            }
        }
    }

    fun handleOpenSendTo(action: ConversationListUiAction.OpenSendTo) {
        val recipients = recipientGroups(uiState.value.activeConversations, contactService.contacts.value)
        messagesUiState.update {
            it.copy(sendTo = SendToPicker(action.caption, action.viewOnce, recipients.toPersistentList()))
        }
    }

    fun handleSendToSelectRecipient(action: ConversationListUiAction.SendToSelectRecipient) {
        messagesUiState.update { it.copy(sendTo = it.sendTo?.toggle(action.recipient)) }
    }

    fun handleCloseSendTo() {
        messagesUiState.update { it.copy(sendTo = null) }
    }

    fun handleConfirmSendTo(openConversation: (Uuid) -> Unit) {
        val state = messagesUiState.value
        val picker = state.sendTo ?: return
        val editor = state.fullScreenOverlay as? FullScreenOverlay.AttachmentData ?: return
        if (picker.selected.isEmpty() || state.isSendingMessage) return
        messagesUiState.update { it.copy(isSendingMessage = true) }
        scope.launch {
            try {
                val files = editor.attachments.map { f ->
                    if (f is AttachmentPendingFile.FileVideo) ensureThumbnail(f) else f
                }
                val attachments = toAttachmentInputs(files)
                val targets = picker.selected.map { conversationIdFor(it) }.distinct()
                val opened = conversationToOpenAfterSend(targets)
                val sentAt = UnixTimeUtc.now()
                val text = picker.caption.trimEnd()
                messagesUiState.update { it.copy(fullScreenOverlay = null, sendTo = null) }
                opened?.let(openConversation)
                // Once for every chat it goes to, not once per chat.
                fileOperationsProvider.withReadableImages(attachments) { readable ->
                    messagesUiState.sendSharedFilesToTargets(
                        targets = targets,
                        visibleConversationId = opened ?: NO_CONVERSATION,
                        text = if (picker.viewOnce) "" else text,
                        attachmentCount = attachments.size,
                        sentAt = Instant.fromEpochMilliseconds(sentAt.milliseconds),
                    ) { messageId, targetId ->
                        bundleAndSend(messageId, targetId, text, readable, replyTo = null, replyToPayloadKey = null, sentAt = sentAt, viewOnce = picker.viewOnce)
                    }
                }
                if (opened == null) sendEvent(ShowInfoMessage(MR.string.chat_send_to_sent))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Logger.e(throwable = e, tag = TAG) { "send to chats failed" }
                sendEvent(
                    if (e is SourceUnavailableException) ShowErrorMessage(MR.string.chat_error_attachment_unavailable)
                    else ShowErrorMessage(MR.string.chat_error_send_files, e.message ?: "")
                )
            } finally {
                messagesUiState.update { it.copy(isSendingMessage = false) }
            }
        }
    }

    /** The chat [recipient] stands for; a contact's 1:1 chat is created when it has none. */
    internal suspend fun conversationIdFor(recipient: RecipientModel): Uuid = when (recipient) {
        is RecipientModel.Contact -> conversationService.oneOnOneConversationId(recipient.contact.odinId)
        is RecipientModel.Conversation -> recipient.conversation.conversation.id
    }

    fun handleCancelReplyToMessage() {
        messagesUiState.update { it.copy(replyToMessage = null, replyToPayloadKey = null) }
    }

    fun handleShowReactionDetails(action: ConversationListUiAction.ShowReactionDetails) {
        messagesUiState.update { it.copy(reactionDetailsMessageId = action.messageId) }
        loadReactionDetails(action.messageId)
    }

    fun handleHideReactionDetails() {
        messagesUiState.update { it.copy(messageReactions = null, isReactionsLoading = false, reactionDetailsMessageId = null) }
    }

    private suspend fun toAttachmentInputs(resolvedFiles: List<AttachmentPendingFile>): List<AttachmentInput> {
        val attachments = mutableListOf<AttachmentInput>()
        resolvedFiles.forEach { attachment ->
            when (attachment) {
                is AttachmentPendingFile.File -> {
                    attachments.add(
                        AttachmentInput(
                            filePath = attachment.file.toUploadPath(fileOperationsProvider),
                            contentType = attachment.sendContentType(),
                            displayName = attachment.file.name,
                        )
                    )
                }

                is AttachmentPendingFile.FileImage -> {
                    attachments.add(
                        attachment.file
                            .toImageAttachmentInput(fileOperationsProvider, attachment.sendContentType())
                            .copy(forceSticker = attachment.forceSticker),
                    )
                }

                is AttachmentPendingFile.FileVideo -> {
                    attachments.add(
                        AttachmentInput(
                            filePath = attachment.file.toUploadPath(fileOperationsProvider),
                            contentType = attachment.sendContentType(),
                            displayName = attachment.sourceFileName ?: attachment.file.name,
                            trimStartMs = attachment.trimStartMs,
                            trimEndMs = attachment.trimEndMs,
                            // Web-only ffmpeg input (blob: object URL); native ffmpeg reads the
                            // withResolvedFile path. Not revoked here — it also backs the sent
                            // bubble's local preview; freed on logout/reload.
                            inputBlobUrl = attachment.playablePath?.takeIf { it.isBlobUrl() },
                        )
                    )
                }

                is AttachmentPendingFile.Gallery -> {
                    attachments.add(
                        AttachmentInput(
                            filePath = attachment.image.file.toUploadPath(fileOperationsProvider),
                            contentType = attachment.sendContentType(),
                            displayName = attachment.image.fileName,
                            forceSticker = attachment.forceSticker,
                        )
                    )
                }

                is AttachmentPendingFile.Audio -> {
                    attachments.add(
                        AttachmentInput(
                            filePath = attachment.audioFile.toUploadPath(fileOperationsProvider),
                            contentType = attachment.sendContentType(),
                            displayName = attachment.audioFile.name,
                            waveformFile = attachment.waveformFile?.toUploadPath(fileOperationsProvider),
                            audioLengthSeconds = attachment.lengthSeconds,
                        )
                    )
                }
            }
        }
        return attachments
    }

    /**
     * Awaits in-flight thumbnail extraction for any FileVideo entries (set up
     * by [AttachmentHandler.extractThumbnailAsync]) and dispatches the message
     * with attachments. Exposed as `internal` because [AttachmentHandler.handleStopRecording]
     * calls it for the audio-send path.
     */
    internal fun addMessageWithFiles(
        conversationId: Uuid,
        content: String,
        files: List<AttachmentPendingFile>,
        replyTo: MessageUiModel? = null,
        replyToPayloadKey: String? = null,
        // Slow work that runs under the "Preparing…" placeholder instead of delaying it.
        prepare: suspend (List<AttachmentInput>) -> List<AttachmentInput> = { it },
        viewOnce: Boolean = false,
    ) {
        val sentAt = UnixTimeUtc.now()
        fun payloadKey(index: Int) = "${ChatProtocol.PAYLOAD_KEY_MESSAGE_WEB}$index"
        scope.launch {
            // If any FileVideo entries still have a thumbnail extraction in flight (the
            // user hit Send before the background poster task finished), wait on it once
            // so the message envelope ships with a poster frame.
            val resolvedFiles = files.map { f ->
                if (f is AttachmentPendingFile.FileVideo) ensureThumbnail(f) else f
            }
            val attachments = toAttachmentInputs(resolvedFiles)

            val newMessageId = Uuid.random()
            Logger.d(tag = TAG) { "addMessageWithFiles: message=$newMessageId conversation=$conversationId files=${files.size}" }

            // Store a local preview context per attachment (keyed by the payload key the
            // MessageAttachmentBuilder will emit), so both the placeholder and the eventual
            // real bubble can render the local preview without fetching from the server.
            // View-once media gets no local preview: nothing may render it before the viewer.
            if (!viewOnce) {
                // A lone photo's bubble takes the photo's shape, so the placeholder briefly waits for it; album tiles are fixed.
                val lonePhoto = resolvedFiles.singleOrNull()
                    ?.takeIf { it is AttachmentPendingFile.FileImage || it is AttachmentPendingFile.Gallery }
                val aspectSoon = lonePhoto?.let { photo -> scope.async { libraryAspect(photo) ?: uprightAspect(attachments.single().filePath) } }
                val aspectNow = aspectSoon?.let { withTimeoutOrNull(PLACEHOLDER_SIZE_WAIT) { it.await() } }
                resolvedFiles.forEachIndexed { index, file ->
                    val payloadKey = payloadKey(index)
                    val ctx: LocalAttachmentContext? = when (file) {
                        is AttachmentPendingFile.FileVideo -> {
                            val bytes = file.thumbnailBytes
                            if (bytes != null) {
                                LocalAttachmentContext.Video(
                                    thumbnailBytes = bytes,
                                    // Web file.file.toString() is a bare filename that fileExists() rejects, so use the
                                    // blob: playablePath there. Native: == file.toString().
                                    localFilePath = file.playablePath ?: file.file.toString(),
                                    aspectRatio = runCatching { ImageUtils.getNaturalSize(bytes).aspectRatio }.getOrNull(),
                                    trimStartMs = file.trimStartMs,
                                    trimEndMs = file.trimEndMs,
                                    durationMs = file.durationMs,
                                )
                            } else null
                        }
                        is AttachmentPendingFile.FileImage -> LocalAttachmentContext.Image(file.file.toString(), aspectNow)
                        is AttachmentPendingFile.Gallery -> LocalAttachmentContext.Image(file.image.file.toString(), aspectNow)
                        is AttachmentPendingFile.File -> null
                        is AttachmentPendingFile.Audio -> null
                    }
                    if (ctx != null) {
                        localVideoContextStore.put(newMessageId, payloadKey, ctx)
                    }
                }
                if (aspectSoon != null && aspectNow == null) {
                    scope.launch {
                        val aspect = aspectSoon.await() ?: return@launch
                        val key = payloadKey(0)
                        // Keep the path: prepare may already have pointed the preview at the file actually sent.
                        val current = localVideoContextStore.get(newMessageId, key) as? LocalAttachmentContext.Image ?: return@launch
                        localVideoContextStore.put(newMessageId, key, current.copy(aspectRatio = aspect))
                    }
                }
            }

            pendingMessageId = newMessageId

            val placeholder = PendingOutgoingMessage(
                id = newMessageId,
                conversationId = conversationId,
                // A view-once caption is for the viewer only, never the sender's own bubble.
                text = if (viewOnce) "" else content,
                attachmentCount = files.size,
                sentAt = Instant.fromEpochMilliseconds(sentAt.milliseconds),
                replyPreview = replyTo?.toReplyPreview(replyToPayloadKey),
            )

            // Register the placeholder, register upload progress, clear the
            // composer, and close the overlay BEFORE the heavy work so the
            // user sees a "Preparing…" bubble in the chat immediately.
            messagesUiState.update { state ->
                state.withPendingSend(placeholder).copy(
                    fullScreenOverlay = null,
                    isSendingMessage = false,
                    replyToMessage = if (replyTo != null) null else state.replyToMessage,
                    replyToPayloadKey = if (replyTo != null) null else state.replyToPayloadKey,
                    // Closing fullScreenOverlay remounts ConversationContent with the
                    // placeholder already present, so its layout-growth auto-follow can't
                    // see growth. This token tells the freshly-mounted list to follow our
                    // own send down to the bottom. See MessageListUiState.scrollToLatestRequest.
                    scrollToLatestRequest = newMessageId,
                )
            }
            // NOTE: do NOT revoke the videos' blob: URLs here — they're now the ffmpeg compress
            // INPUT and are consumed by the async upload (revoked in writeFileFromUrl once written
            // into MEMFS). Unattach/dismiss still revoke for never-sent attachments.
            clearComposerDraft(conversationId)

            scope.launch {
                try {
                    messagesUiState.sendUnderPlaceholder(newMessageId) {
                        val prepared = prepare(attachments)
                        prepared.forEachIndexed { index, input ->
                            if (input.filePath == attachments[index].filePath) return@forEachIndexed
                            val preview = localVideoContextStore.get(newMessageId, payloadKey(index))
                            if (preview is LocalAttachmentContext.Image) {
                                localVideoContextStore.put(newMessageId, payloadKey(index), preview.copy(localFilePath = input.filePath))
                            }
                        }
                        fileOperationsProvider.withReadableImages(prepared) { readable ->
                            bundleAndSend(newMessageId, conversationId, content, readable, replyTo, replyToPayloadKey, sentAt, viewOnce)
                        }
                    }
                    jumpToLatestAfterOwnSend(conversationId)
                } catch (e: Throwable) {
                    // Throwable, not Exception: a missing platform impl throws kotlin.NotImplementedError
                    // (an Error, not an Exception). Catching only Exception let that escape, killing the
                    // coroutine and leaving the bubble stuck on "Preparing" forever. Re-throw
                    // CancellationException so structured-concurrency cancellation still propagates.
                    if (e is kotlin.coroutines.cancellation.CancellationException) throw e
                    Logger.e(
                        throwable = e,
                        tag = TAG
                    ) { "addMessageWithFiles failed for message=$newMessageId conversation=$conversationId" }
                    messagesUiState.update { state ->
                        state.copy(
                            replyToMessage = replyTo ?: state.replyToMessage,
                            replyToPayloadKey = if (replyTo != null) replyToPayloadKey else state.replyToPayloadKey,
                        )
                    }
                    sendEvent(
                        // Fail soft: a disposable pre-encryption source was swept/evicted (or its
                        // content://`/`ph:// grant revoked) before send. No outbox row was enqueued
                        // — the right fix is to re-pick, not retry.
                        if (e is SourceUnavailableException)
                            ShowErrorMessage(MR.string.chat_error_attachment_unavailable)
                        else
                            ShowErrorMessage(MR.string.chat_error_send_files, e.message ?: "")
                    )
                }
            }
        }
    }

    /**
     * Checks for pending shared content (from iOS share extension handoff)
     * and sends it to the given conversation automatically.
     */
    internal suspend fun processPendingSharedContent(
        conversationId: Uuid,
        trigger: ConversationLoadTrigger,
    ) {
        // Only a share-intent navigation may auto-send the pending descriptor. Any other
        // open of this conversation (notification tap, ordinary navigation) must NOT consume
        // it — otherwise a descriptor left on disk from an earlier share would be re-sent the
        // next time its target conversation is opened. The claim below removes the descriptor,
        // so a second ShareIntent navigation while a long send runs (launcher shortcut, text
        // share to the same chat) finds nothing and cannot send it twice.
        if (trigger != ConversationLoadTrigger.ShareIntent) return

        fun targetsOf(d: SharedContentDescriptor) =
            d.allTargetConversationIds().mapNotNull { runCatching { Uuid.parse(it) }.getOrNull() }
        val descriptor = shareContentProcessor.claimPendingContent { targetsOf(it).firstOrNull() == conversationId }
            ?: return
        val targets = targetsOf(descriptor)

        Logger.i(tag = "ConversationListViewModel") {
            "Processing shared content: type=${descriptor.contentType}, files=${descriptor.fileNames.size}, " +
                "textLen=${descriptor.text?.length}, hasUrl=${!descriptor.url.isNullOrBlank()}"
        }

        try {
            val text = descriptor.resolveMessageBody()

            // Never send an empty message: a share that resolves to nothing is a failed
            // extraction, and silently sending a blank bubble loses the user's content
            // without telling them (#1097). Policy lives in hasSendableContent() so it
            // is locked by SharedContentDescriptorTest rather than only by this branch.
            if (!descriptor.hasSendableContent()) {
                Logger.w(tag = "ConversationListViewModel") {
                    "Shared content resolved to nothing (type=${descriptor.contentType}) — not sending"
                }
                sendEvent(ShowErrorMessage(MR.string.chat_error_shared_content_unreadable))
                return
            }

            val contactCard = SharedVCardDetector.detect(
                descriptor = descriptor,
                fileSize = { fileOperationsProvider.getFileSize(shareContentProcessor.resolveFilePath(it)) },
                readFileText = {
                    fileOperationsProvider
                        .readFileBytes(shareContentProcessor.resolveFilePath(it))
                        .decodeToString()
                },
            )?.let { vCardDescriptorFactory.toDescriptor(it) }

            if (contactCard != null) {
                sendToEveryTarget(targets, conversationId) { targetId ->
                    val newMessageId = Uuid.random()
                    if (targetId == conversationId) pendingMessageId = newMessageId
                    chatMessageSenderService.sendNewTypedMessage(
                        messageUniqueId = newMessageId,
                        conversationId = targetId,
                        content = MessageContent.ContactCard(contactCard),
                        previousMessageUniqueId = null,
                    )
                }
                return
            }

            if (descriptor.fileNames.isEmpty()) {
                sendToEveryTarget(targets, conversationId) { targetId ->
                    if (targetId == conversationId) {
                        addMessage(targetId, text)
                    } else {
                        chatMessageSenderService.sendNewMessage(
                            messageUniqueId = Uuid.random(),
                            conversationId = targetId,
                            messageText = text,
                            previousMessageUniqueId = null,
                            payloadBundle = null,
                        )
                    }
                }
            } else {
                // Build AttachmentInput list from shared files
                val attachments =
                    descriptor.fileNames.zip(descriptor.mimeTypes).map { (name, mime) ->
                        val filePath = shareContentProcessor.resolveFilePath(name)
                        AttachmentInput(
                            filePath = filePath,
                            contentType = mime,
                            displayName = name.substringAfterLast('/'),
                        )
                    }

                attachments.firstOrNull { !fileOperationsProvider.sourceExists(it.filePath) }
                    ?.let { throw SourceUnavailableException(it.filePath) }

                val sentAt = UnixTimeUtc.now()

                // Awaited, not launched: the finally below deletes the shared files being encoded.
                messagesUiState.sendSharedFilesToTargets(
                    targets = targets,
                    visibleConversationId = conversationId,
                    text = text,
                    attachmentCount = attachments.size,
                    sentAt = Instant.fromEpochMilliseconds(sentAt.milliseconds),
                ) { messageId, targetId ->
                    pendingMessageId = messageId
                    bundleAndSend(messageId, targetId, text, attachments, replyTo = null, replyToPayloadKey = null, sentAt = sentAt, viewOnce = false)
                }
            }
        } catch (e: CancellationException) {
            Logger.w(tag = "ConversationListViewModel") { "shared content send cancelled message=$pendingMessageId" }
            throw e
        } catch (e: SourceUnavailableException) {
            // Shared-in source vanished before send (no outbox row enqueued) — re-pick.
            Logger.w(tag = "ConversationListViewModel") { "Shared content source unavailable: ${e.path}" }
            sendEvent(ShowErrorMessage(MR.string.chat_error_shared_file_unavailable))
        } catch (e: Exception) {
            Logger.e(tag = "ConversationListViewModel") { "Failed to send shared content: ${e.message}" }
            sendEvent(ShowErrorMessage(MR.string.chat_error_send_shared_content, e.message ?: ""))
        } finally {
            shareContentProcessor.cleanup(descriptor)
        }
    }

    // PhotoKit already knows a library pick's upright size; reading it to find out would fetch the whole photo.
    private fun libraryAspect(file: AttachmentPendingFile): Float? =
        (file as? AttachmentPendingFile.Gallery)?.image
            ?.takeIf { fileOperationsProvider.isPhotoLibraryAsset(it.file.toString()) && it.width > 0 && it.height > 0 }
            ?.let { it.width.toFloat() / it.height }

    private suspend fun uprightAspect(path: String): Float? = uprightSize(path)?.aspectRatio

    private suspend fun uprightSize(path: String): ImageSize? = try {
        readImageSize(path, fileOperationsProvider)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        // Throwable: an Error here (out of memory, a missing platform impl) must not abort the send.
        Logger.w(tag = TAG, throwable = e) { "No size for $path" }
        null
    }

    private suspend fun bundleAndSend(
        messageId: Uuid,
        conversationId: Uuid,
        content: String,
        attachments: List<AttachmentInput>,
        replyTo: MessageUiModel?,
        replyToPayloadKey: String?,
        sentAt: UnixTimeUtc,
        viewOnce: Boolean,
    ) {
        if (replyTo != null) {
            Logger.d(tag = TAG) { "addMessageWithFiles: reply message=$messageId conversation=$conversationId replyTo=${replyTo.id}" }
        }
        chatMessageSenderService.sendAttachmentsMessage(
            viewOnce = viewOnce,
            messageId = messageId,
            conversationId = conversationId,
            text = content,
            attachments = attachments,
            replyTo = replyTo?.toReplyPreview(replyToPayloadKey),
            sentAt = sentAt,
            fileOperationsProvider = fileOperationsProvider,
            quality = userPreferences.sendQuality(SendQualityApp.Chat),
        )
    }

    private fun editMessage(messageId: Uuid, versionTag: Uuid, content: String) {
        scope.launch {
            try {
                chatMessageSenderService.updateMessage(
                    messageId = messageId,
                    versionTag = versionTag,
                    content = content
                )
                messagesUiState.update {
                    it.copy(
                        isEditingMessageId = null,
                        isEditingVersionTag = null
                    )
                }
                messageInputTextState.clear()
            } catch (e: Exception) {
                sendEvent(ShowErrorMessage(MR.string.chat_error_edit_message, e.message ?: ""))
            } finally {
                messagesUiState.update { it.copy(isSendingMessage = false) }
            }
        }
    }

    /**
     * After the user sends their own message, jump to the latest page if the
     * loaded window is paged up in history ([MessageListUiState.hasNewerMessages]
     * == true — they scrolled up, or the window was trimmed past MAX_WINDOW_SIZE).
     *
     * In that state the optimistic message was gated out of the window by
     * ChatMessageStream's `hasNewerMessages` guard, so it isn't visible. Reusing
     * the [ConversationListUiAction.ScrollToLatest] arm reloads the newest page
     * (which now contains the just-written optimistic message) and lands on it at
     * the bottom — matching Signal/WhatsApp, where typing while scrolled up moves
     * you down to your message. A no-op when already at the latest (the normal
     * auto-follow in ConversationContent handles that case).
     *
     * Call only after the send's suspend call returns, so the optimistic DB write
     * the reload re-reads has completed.
     */
    private fun jumpToLatestAfterOwnSend(conversationId: Uuid) {
        if (messagesUiState.value.hasNewerMessages) {
            dispatch(ConversationListUiAction.ScrollToLatest(conversationId))
        }
    }

    private fun addMessage(
        conversationId: Uuid,
        content: String,
        payloadRenderers: List<PayloadRenderer> = emptyList(),
    ) {
        scope.launch {
            val newMessageId = Uuid.random()
            try {
                messageInputTextState.clearedForSend(content) {
                    val payloadBundle = payloadRenderers.toCombinedPayloadBundle(fileOperationsProvider)

                    pendingMessageId = newMessageId
                    registerLocalPreviewContexts(newMessageId, payloadBundle)
                    Logger.d(tag = TAG) { "addMessage: message=$newMessageId conversation=$conversationId" }

                    // Arm the own-send follow before the send: this path adds no placeholder,
                    // so the consuming effect waits for this id to land in the list (#995).
                    messagesUiState.update { it.copy(scrollToLatestRequest = newMessageId) }

                    // Location is a typed kind (= Event): the coordinate descriptor rides in the header
                    // (appData), the map PNG stays a chat_loc payload. Sending it through the typed path
                    // is what lets a live-share toggle edit the descriptor via updateMessage().
                    val locationPreview =
                        payloadRenderers.filterIsInstance<LocationPreviewRenderer>().firstOrNull()?.preview
                    if (locationPreview != null && payloadRenderers.size == 1) {
                        // Carry the user's typed caption in the descriptor (a typed message has no separate
                        // text body); cap it so the header descriptor stays well under the 7 KB budget.
                        val caption = content.trim().ifBlank { null }?.truncateToCodePoints(2000)
                        chatMessageSenderService.sendNewTypedMessage(
                            messageUniqueId = newMessageId,
                            conversationId = conversationId,
                            content = MessageContent.Location(
                                LocationPreviewPayloadBuilder.descriptorFor(locationPreview).copy(caption = caption)
                            ),
                            previousMessageUniqueId = null,
                            payloadBundle = payloadBundle,
                        )
                    } else {
                        chatMessageSenderService.sendNewMessage(
                            messageUniqueId = newMessageId,
                            conversationId = conversationId,
                            messageText = content,
                            previousMessageUniqueId = null,
                            payloadBundle = payloadBundle,
                            dataType = payloadRenderers.toMessageDataType(),
                        )
                    }
                }
                clearComposerDraft(conversationId)
                jumpToLatestAfterOwnSend(conversationId)
                Logger.d(tag = TAG) { "addMessage: complete message=$newMessageId" }
            } catch (e: Exception) {
                Logger.e(
                    throwable = e,
                    tag = TAG
                ) { "addMessage failed for conversation=$conversationId" }
                sendEvent(ShowErrorMessage(MR.string.chat_error_send_message, e.message ?: ""))
            } finally {
                messagesUiState.update { it.copy(isSendingMessage = false) }
            }
        }
    }

    /**
     * Register the plaintext local copy of a link preview's OG image so the optimistic bubble can
     * render it crisp via AsyncImage while the payload uploads — instead of the 20px embedded
     * tinyThumb. [PayloadFile.filePath] is the same temp file that feeds the encryption pipeline,
     * which reads it and writes ciphertext to a *separate* file (see PayloadBundleEncryptionService),
     * so it stays plaintext and decodable for the upload window. A present
     * [PayloadFile.previewThumbnail] is the signal that a real raster image was produced — the
     * no-image case writes a 1-byte sentinel we must not hand to Coil. Keyed by the link payload key
     * so MediaItem can look it up by (messageId, payloadKey).
     */
    private fun registerLocalPreviewContexts(messageId: Uuid, bundle: PayloadBundle?) {
        bundle?.payloads?.forEach { payload ->
            if (payload.key == ChatProtocol.PAYLOAD_KEY_LINKS && payload.previewThumbnail != null) {
                localVideoContextStore.put(
                    messageId,
                    payload.key,
                    LocalAttachmentContext.Image(localFilePath = payload.filePath, aspectRatio = null),
                )
            }
        }
    }

    private fun replyToMessage(
        conversationId: Uuid,
        replyTo: MessageUiModel,
        replyToPayloadKey: String?,
        content: String,
        payloadRenderers: List<PayloadRenderer> = emptyList(),
    ) {
        scope.launch {
            val newMessageId = Uuid.random()
            try {
                messageInputTextState.clearedForSend(content) {
                    val payloadBundle = payloadRenderers.toCombinedPayloadBundle(fileOperationsProvider)

                    pendingMessageId = newMessageId
                    registerLocalPreviewContexts(newMessageId, payloadBundle)
                    Logger.d(tag = TAG) { "replyToMessage: message=$newMessageId conversation=$conversationId replyTo=${replyTo.id}" }

                    // Arm the own-send follow before the send: this path adds no placeholder,
                    // so the consuming effect waits for this id to land in the list (#995).
                    messagesUiState.update { it.copy(scrollToLatestRequest = newMessageId) }

                    chatMessageSenderService.replyToMessage(
                        messageUniqueId = newMessageId,
                        conversationId = conversationId,
                        replyTo = replyTo.toReplyPreview(replyToPayloadKey),
                        messageText = content,
                        previousMessageUniqueId = null,
                        payloadBundle = payloadBundle,
                        dataType = payloadRenderers.toMessageDataType(),
                    )
                }
                clearComposerDraft(conversationId)
                messagesUiState.update { it.copy(replyToMessage = null, replyToPayloadKey = null) }
                jumpToLatestAfterOwnSend(conversationId)
                Logger.d(tag = TAG) { "replyToMessage: complete message=$newMessageId" }
            } catch (e: Exception) {
                Logger.e(
                    throwable = e,
                    tag = TAG
                ) { "replyToMessage failed for conversation=$conversationId" }
                sendEvent(ShowErrorMessage(MR.string.chat_error_send_reply, e.message ?: ""))
            } finally {
                messagesUiState.update { it.copy(isSendingMessage = false) }
            }
        }
    }

    private fun loadReactionDetails(messageId: Uuid) {
        messagesUiState.update { it.copy(isReactionsLoading = true, messageReactions = emptyList()) }
        scope.launch {
            try {
                val rawReactions = chatMessageActionService.getReactions(messageId)
                val reactions = rawReactions.map { reaction ->
                    val displayName = contactService.resolveByOdinId(reaction.odinId).name
                    ReactionDisplayItem(
                        odinId = reaction.odinId.domainName,
                        displayName = displayName,
                        emoji = reaction.emoji,
                    )
                }
                messagesUiState.update {
                    it.copy(messageReactions = reactions, isReactionsLoading = false)
                }
            } catch (_: Exception) {
                messagesUiState.update { it.copy(isReactionsLoading = false, messageReactions = null) }
            }
        }
    }
}

internal fun MessageUiModel.toReplyPreview(payloadKey: String? = null): ReplyPreview {
    val viewOnce = messageContent as? MessageContent.ViewOnce
    val item = quotedGalleryItem(payloadKey)?.payload
    return ReplyPreview(
        replyUniqueId = id,
        authorOdinId = originalAuthor?.domainName ?: "null",
        // The kind word only: a view-once descriptor carries the caption and its media must never be quoted.
        // Trim before truncate: leading newlines would otherwise render as a bare "…" in the quote.
        message = viewOnce?.displayLabel ?: content.trim().truncateToCodePoints(80),
        previewThumbnail = if (item != null) {
            item.takeIf { it.isVisualMedia() }?.previewThumbnail?.toEmbeddedThumb()
        } else {
            previewThumbnail.takeIf { replyQuoteConversationMediaPayloads().firstOrNull()?.isVisualMedia() == true }
        },
        context = (messageContent as? MessageContent.Event)?.descriptor
            ?.let { ReplyContext.event(it.startUtcMs) },
        payloadKey = item?.key,
    )
}
