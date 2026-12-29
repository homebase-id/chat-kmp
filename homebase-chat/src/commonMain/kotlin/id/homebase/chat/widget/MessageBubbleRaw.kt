package id.homebase.chat.widget

import id.homebase.core.util.usesTouchUx
import id.homebase.core.util.supportsTouchGestures
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.unit.Dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.homebase.api.client.KeyHeader
import id.homebase.chat.agentui.AgentUiActionBubble
import id.homebase.chat.agentui.AgentUiBubble
import id.homebase.api.common.OdinId
import id.homebase.api.client.drives.files.DescriptorContent
import androidx.compose.ui.geometry.Offset
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.chat.contactcard.ContactCardBubble
import id.homebase.chat.contactcard.contactCardPhotoData
import id.homebase.chat.contactcard.ContactCardDescriptor
import id.homebase.chat.profilecard.ProfileCardBubble
import id.homebase.chat.fileshare.FileShareBubble
import id.homebase.chat.fileshare.FileShareDescriptor
import id.homebase.chat.conversationlist.DecryptedFileKey
import id.homebase.chat.conversationlist.MessageClusterPosition
import id.homebase.chat.conversationlist.UploadStatus
import id.homebase.chat.services.ReplyPreview
import id.homebase.chat.services.ChatDeliveryStatus
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.dice.DiceRollBubble
import id.homebase.chat.event.EventBubble
import id.homebase.chat.groodle.GroodleBubble
import id.homebase.chat.calling.CallEventBubble
import id.homebase.chat.calling.LocalCallStarter
import id.homebase.chat.poll.PollBubble
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.viewonce.ViewOnceBubble
import id.homebase.chat.viewonce.VIEW_ONCE_PAYLOAD_KEY
import id.homebase.chat.viewonce.ViewOnceRules
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.ui.theme.Dimens
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.resources.chat_moment_shared_you
import id.homebase.resources.chat_moment_sharing
import id.homebase.resources.chat_moment_sharing_failed
import id.homebase.resources.chat_moment_marked
import id.homebase.resources.chat_moment_marking
import id.homebase.resources.chat_moment_mark_failed
import id.homebase.resources.chat_moment_removed
import id.homebase.resources.chat_moment_removing
import id.homebase.resources.chat_moment_remove_failed
import androidx.compose.material.icons.outlined.AutoAwesome
import id.homebase.chat.calling.EventBubbleLayout
import id.homebase.core.ui.theme.withEmojiFont
import id.homebase.core.util.formatMessageTimestamp
import id.homebase.core.util.ifTrue
import id.homebase.core.util.usesPointerUx
import id.homebase.core.util.isEmojiContentOnly
import id.homebase.core.util.isMobile
import id.homebase.core.util.stripComposerLineBreakArtifacts
import id.homebase.core.widget.SelectionContainerWithMenu
import id.homebase.core.widget.VoiceNoteSender
import id.homebase.resources.MR
import id.homebase.resources.chat_message_deleted
import id.homebase.resources.chat_message_edited
import id.homebase.resources.chat_message_read_more
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Mobile-only collapsed line cap for header-resident long message bodies (Task F).
 * Bodies exceeding this many lines render an inline "Read more" expander instead of
 * spilling past a screenful. Desktop ignores this and always shows the full body.
 *
 * NOTE: this is only ever passed to Compose `maxLines` (clamped internally by text
 * layout) — it is never used as an array index or loop bound.
 */
private const val CollapsedBodyMaxLines = 10

/**
 * Per-message "Read more" expanded flag, owned ABOVE the LazyColumn (in
 * `ConversationContent`) and keyed by the message's stable uniqueId. The bubble's own
 * composition slot is recreated whenever the LazyColumn recomposes (a new message
 * arrives) or a recycled slot is reused on scroll — a `remember(message.id)` flag held
 * inside the item is lost on both, so an expanded long body would collapse back to
 * truncated when a new message arrived. Hoisting the flag here makes it survive that
 * churn while only the bubbles that read a changed entry recompose (SnapshotStateMap).
 */
internal val LocalExpandedMessages = compositionLocalOf<SnapshotStateMap<Uuid, Boolean>?> { null }

/**
 * Core message bubble composable that renders message content with smart layout.
 *
 * Features:
 * - Renders rich HTML text content with proper formatting
 * - Displays media attachments (images, videos, etc.)
 * - Smart timestamp positioning: fits on last line of text when space permits, otherwise creates
 * new line
 * - Long-press animation with spring physics on mobile devices
 * - Gradient overlay on media-only messages for timestamp readability
 * - Different styling for sent vs received messages
 *m
 * @param modifier Modifier to be applied to the message bubble surface.
 * @param message The message content
 * @param sentByYou Whether this message was sent by the current user (affects styling).
 * @param onLongClick Callback invoked when user performs a long-press on the bubble.
 * @param onMediaClick Callback invoked when user clicks on a media attachment.
 * @param sharedTransitionScope The shared transition scope for animations.
 * @param animatedVisibilityScope The animated visibility scope for animations.
 */
@Composable
fun MessageBubbleRaw(
    modifier: Modifier = Modifier,
    message: MessageUiModel,
    decryptedFiles: ImmutableMap<DecryptedFileKey, String>,
    sentByYou: Boolean,
    currentOdinId: String = "",
    clusterPosition: MessageClusterPosition = MessageClusterPosition.ALONE,
    isGroupConversation: Boolean = false,
    authorName: String? = null,
    authorColor: Color? = null,
    onLongClick: () -> Unit,
    // Null keeps combinedClickable's single-tap path undelayed for bubbles that can't react.
    onDoubleClick: (() -> Unit)? = null,
    onMediaClick: (PayloadDescriptor) -> Unit,
    // Long-press on one media item, or right-click on one gallery cell; a null [onMediaLongClick] falls back to [onLongClick].
    onMediaLongClick: ((PayloadDescriptor) -> Unit)? = null,
    onMediaSecondaryPress: ((PayloadDescriptor) -> Unit)? = null,
    onClickMessageId: (Uuid) -> Unit,
    onClickReply: (ReplyPreview) -> Unit,
    onRequestDecryptedFile: ((PayloadDescriptor) -> Unit)? = null,
    liveControls: LiveLocationBubbleControls? = null,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    downloadingFiles: Set<String>,
    onShowMoreClick: (() -> Unit)? = null,
    isPendingSend: Boolean = message.isPendingSend,
    uploadStatus: UploadStatus? = null,
    replyMessages: ImmutableMap<Uuid, MessageUiModel> = persistentMapOf(),
    searchQuery: String = "",
    isCurrentSearchResult: Boolean = false,
    chainCap: Int? = null,
    onSaveContactCard: ((card: ContactCardDescriptor, alreadySaved: Boolean) -> Unit)? = null,
    onOpenFileShare: ((share: FileShareDescriptor, sharer: OdinId?) -> Unit)? = null,
    onMessageIdentity: ((String) -> Unit)? = null,
    // Rendered as a preview of a message (action-menu header, message info, reply quote) rather
    // than as the message itself: typed bubbles must not open their full-screen detail from here.
    displayOnly: Boolean = false,
    showVoiceNoteSender: Boolean = false,
) {
    val voiceNoteSender = remember(
        showVoiceNoteSender, sentByYou, message.originalAuthor, message.displayName, currentOdinId,
    ) {
        // An outgoing message carries no originalAuthor, so fall back to the signed-in identity.
        // OdinId(String) validates the domain and throws, and currentOdinId defaults to blank.
        val odinId = message.originalAuthor
            ?: currentOdinId.takeIf { sentByYou && it.isNotBlank() }?.let { OdinId(it) }
        odinId
            ?.takeIf { showVoiceNoteSender }
            ?.let { VoiceNoteSender(it, message.displayName, isYou = sentByYou) }
    }

    // Explicit, not ambient: the feed renders through ChatMarkdown too and must not pick this up.
    val mentionNames = LocalMentionNames.current
    val mentionContext = remember(currentOdinId, mentionNames, sentByYou) {
        MentionContext(
            selfOdinId = currentOdinId.takeIf { it.isNotBlank() },
            names = mentionNames,
            sentBubble = sentByYou,
        )
    }

    // #814: render the timestamp + delivery footer only on the last bubble of a
    // same-sender cluster (END/ALONE), or whenever a sent message failed to deliver.
    val showMessageFooter = clusterPosition == MessageClusterPosition.END ||
        clusterPosition == MessageClusterPosition.ALONE ||
        (sentByYou && message.messageAppData.deliveryStatus == ChatDeliveryStatus.Failed.value)

    // Typed rich-content (event today; poll/doodle later) bypasses the text+media
    // path entirely — each kind paints its own bubble, with its own background and
    // click handling. Long-press / reactions / replies are added per-kind in their
    // own slice.
    when (val content = message.messageContent) {
        is MessageContent.Event -> {
            // Optional cover photo rides as a chat_web* image payload on the event
            // message. EventBubble renders it rounded above the card (tapping it
            // opens the event detail, not the media viewer) and in the detail too.
            val coverPayload = message.payloads?.firstOrNull {
                it.isImage() && it.key.startsWith(ChatProtocol.PAYLOAD_KEY_MESSAGE_WEB)
            }
            EventBubble(
                descriptor = content.descriptor,
                modifier = modifier,
                messageId = message.id.takeIf { !displayOnly },
                conversationId = message.conversationId.takeIf { !displayOnly },
                ownReactions = message.ownReactions,
                reactionSummary = message.reactionPreview,
                organizer = message.originalAuthor,
                onLongClick = onLongClick,
                coverPayload = coverPayload,
                coverFileId = message.fileId,
                coverKeyHeader = message.keyHeader,
                coverPreviewThumbnail = message.previewThumbnail,
            )
            return
        }
        is MessageContent.DiceRoll -> {
            DiceRollBubble(
                descriptor = content.descriptor,
                currentOdinId = currentOdinId,
                chainCap = chainCap,
                modifier = modifier,
            )
            return
        }
        is MessageContent.Groodle -> {
            GroodleBubble(
                descriptor = content.descriptor,
                modifier = modifier,
                messageId = message.id.takeIf { !displayOnly },
                conversationId = message.conversationId.takeIf { !displayOnly },
                ownReactions = message.ownReactions,
                reactionSummary = message.reactionPreview,
                organizer = message.originalAuthor,
                onLongClick = onLongClick,
            )
            return
        }
        is MessageContent.ContactCard -> {
            // No edited marker: MessageMapper hard-codes isEdited = false for every typed kind.
            val cardInfoText = formatMessageTimestamp(message.userDate)
            val onSaveCard = remember(onSaveContactCard, displayOnly) {
                onSaveContactCard?.takeIf { !displayOnly }
            }
            val cardPhoto = remember(message.fileId, message.payloads, message.keyHeader) {
                contactCardPhotoData(
                    payloads = message.payloads,
                    driveId = chatTargetDrive.alias,
                    fileId = message.fileId,
                    keyHeader = message.keyHeader,
                    previewThumbnail = message.previewThumbnail,
                )
            }
            ContactCardBubble(
                descriptor = content.descriptor,
                modifier = modifier,
                // displayOnly owns the whole action surface, not just the detail: a preview must
                // not offer Save either, whatever the host handed down.
                onSaveToContacts = onSaveCard,
                onMessageIdentity = onMessageIdentity?.takeIf { !displayOnly },
                onLongClick = onLongClick,
                canOpenDetail = !displayOnly,
                // From the envelope, not the card: the card's own odinId is attacker-controlled.
                authorOdinId = message.originalAuthor?.domainName,
                photo = cardPhoto,
                footer = {
                    MessageTimestampFooter(
                        visible = showMessageFooter,
                        infoText = cardInfoText,
                        contentColor = LocalContentColor.current,
                        showDeliveryStatus = sentByYou && !message.isDeleted,
                        isPendingSend = isPendingSend,
                        deliveryStatus = message.messageAppData.deliveryStatus,
                        pendingSince = message.userDate,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                },
            )
            return
        }
        is MessageContent.ProfileCard -> {
            val picture = remember(message.fileId, message.payloads, message.keyHeader) {
                contactCardPhotoData(
                    payloads = message.payloads,
                    driveId = chatTargetDrive.alias,
                    fileId = message.fileId,
                    keyHeader = message.keyHeader,
                    previewThumbnail = message.previewThumbnail,
                )
            }
            val infoText = formatMessageTimestamp(message.userDate)
            ProfileCardBubble(
                descriptor = content.descriptor,
                picture = picture,
                // The card is its sender's: an outgoing message carries no originalAuthor.
                authorOdinId = (if (sentByYou) currentOdinId.ifBlank { null } else message.originalAuthor?.domainName)?.takeIf { !displayOnly },
                onLongClick = onLongClick,
                modifier = modifier,
                footer = {
                    MessageTimestampFooter(
                        visible = showMessageFooter,
                        infoText = infoText,
                        contentColor = LocalContentColor.current,
                        showDeliveryStatus = sentByYou && !message.isDeleted,
                        isPendingSend = isPendingSend,
                        deliveryStatus = message.messageAppData.deliveryStatus,
                        pendingSince = message.userDate,
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp),
                    )
                },
            )
            return
        }
        is MessageContent.FileShare -> {
            val open = onOpenFileShare?.takeIf { !displayOnly }
            // From the envelope: an outgoing message carries no originalAuthor.
            val sharer = if (sentByYou) null else message.originalAuthor
            FileShareBubble(
                descriptor = content.descriptor,
                sharer = sharer?.domainName,
                modifier = modifier,
                onOpen = content.descriptor?.let { d -> open?.let { { it(d, sharer) } } },
                onLongClick = onLongClick,
                footer = {
                    MessageTimestampFooter(
                        visible = showMessageFooter,
                        infoText = formatMessageTimestamp(message.userDate),
                        contentColor = LocalContentColor.current,
                        showDeliveryStatus = sentByYou && !message.isDeleted,
                        isPendingSend = isPendingSend,
                        deliveryStatus = message.messageAppData.deliveryStatus,
                        pendingSince = message.userDate,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                },
            )
            return
        }
        is MessageContent.ViewOnce -> {
            val containerColor =
                if (sentByYou) HomebaseTheme.extendedColors.bubbleSentSurface
                else MaterialTheme.colorScheme.surfaceContainerHigh
            val contentColor =
                if (sentByYou) HomebaseTheme.extendedColors.bubbleSentOnSurface
                else MaterialTheme.colorScheme.onSurface
            // sentByYou already settled authorship; hand the rules an identity that agrees with it.
            val viewOnceMe = if (sentByYou) message.originalAuthor else null
            val (viewOnceState, openedCount) = remember(message, viewOnceMe, sentByYou) {
                ViewOnceRules.stateOf(message, Clock.System.now().toEpochMilliseconds(), viewOnceMe) to
                    if (sentByYou) ViewOnceRules.openedCount(message) else 0
            }
            ViewOnceBubble(
                descriptor = content.descriptor,
                isOutgoing = sentByYou,
                isGroup = isGroupConversation,
                state = viewOnceState,
                openedCount = openedCount,
                canView = isMobile(),
                onOpen = remember(message, displayOnly) {
                    val payload = message.payloads?.firstOrNull { it.key == VIEW_ONCE_PAYLOAD_KEY }
                    if (payload != null && !displayOnly) {
                        { onMediaClick(payload) }
                    } else null
                },
                onLongClick = onLongClick,
                onDoubleClick = onDoubleClick,
                shape = remember(sentByYou, clusterPosition) { messageBubbleShape(sentByYou, clusterPosition) },
                containerColor = containerColor,
                contentColor = contentColor,
                authorName = authorName,
                authorColor = authorColor,
                modifier = modifier,
                footer = { footerColor ->
                    MessageTimestampFooter(
                        infoText = formatMessageTimestamp(message.userDate),
                        contentColor = footerColor,
                        showDeliveryStatus = sentByYou && !message.isDeleted,
                        isPendingSend = isPendingSend,
                        deliveryStatus = message.messageAppData.deliveryStatus,
                        pendingSince = message.userDate,
                    )
                },
            )
            return
        }
        is MessageContent.Unknown -> {
            UnknownMessageBubble(
                dataType = content.dataType,
                modifier = modifier,
            )
            return
        }
        is MessageContent.Moment -> {
            // My moment keeps a bubble until it's on the server, for its failed icon and retry; then the chat shows a status line.
            val descriptor = content.descriptor
            if (sentByYou && descriptor != null) {
                val failed = message.isFailedSend
                val title = when {
                    message.isOnServer && descriptor.isShared -> null
                    message.isOnServer -> if (descriptor.isRetraction) MR.string.chat_moment_removed else MR.string.chat_moment_marked
                    descriptor.isRetraction -> if (failed) MR.string.chat_moment_remove_failed else MR.string.chat_moment_removing
                    descriptor.isShared -> if (failed) MR.string.chat_moment_sharing_failed else MR.string.chat_moment_sharing
                    else -> if (failed) MR.string.chat_moment_mark_failed else MR.string.chat_moment_marking
                }
                MomentSendingBubble(
                    title = title?.let { stringResource(it) } ?: pluralStringResource(MR.plurals.chat_moment_shared_you, 1, 1),
                    clusterPosition = clusterPosition,
                    sentAt = message.userDate,
                    isPendingSend = isPendingSend,
                    deliveryStatus = message.messageAppData.deliveryStatus,
                    modifier = modifier,
                )
            } else {
                // A moment this build won't show as its status line: its descriptor is unreadable.
                UnknownMessageBubble(
                    dataType = ChatProtocol.ChatMomentMessageDataType,
                    modifier = modifier,
                )
            }
            return
        }
        is MessageContent.CallEvent -> {
            val callBack = LocalCallStarter.current?.takeIf { it.idle && !displayOnly }?.start
            val descriptor = content.descriptor
            CallEventBubble(
                descriptor = descriptor,
                isOwn = sentByYou,
                modifier = modifier,
                onCallBack = if (callBack != null && descriptor != null) ({ callBack(descriptor.video) }) else null,
                shape = remember(sentByYou, clusterPosition) { messageBubbleShape(sentByYou, clusterPosition) },
                containerColor = if (sentByYou) HomebaseTheme.extendedColors.bubbleSentSurface else MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = if (sentByYou) HomebaseTheme.extendedColors.bubbleSentOnSurface else MaterialTheme.colorScheme.onSurface,
                footer = { footerColor ->
                    MessageTimestampFooter(
                        infoText = formatMessageTimestamp(message.userDate),
                        contentColor = footerColor,
                        showDeliveryStatus = false,
                        isPendingSend = isPendingSend,
                        deliveryStatus = message.messageAppData.deliveryStatus,
                        pendingSince = message.userDate,
                    )
                },
            )
            return
        }
        is MessageContent.AgentUi -> {
            val timestamp = formatMessageTimestamp(message.userDate)
            // The agent edits a card by bumping its rev (0 on the first send).
            val edited = message.isEdited || (content.descriptor?.rev ?: 0) > 0
            val infoText = if (edited) "${stringResource(MR.string.chat_message_edited)} $timestamp" else timestamp
            AgentUiBubble(
                content = content,
                message = message,
                displayOnly = displayOnly,
                sentByYou = sentByYou,
                modifier = modifier,
                onLongClick = onLongClick,
                onImageClick = onMediaClick.takeUnless { displayOnly },
                onImageSecondaryPress = onMediaSecondaryPress,
                shape = remember(sentByYou, clusterPosition) {
                    messageBubbleShape(sentByYou, clusterPosition, big = Dimens.AgentUi.cardCornerRadius)
                },
                authorName = authorName,
                authorColor = authorColor,
                // Null when hidden, so a mid-cluster card keeps no empty footer row.
                footer = if (!showMessageFooter) null else {
                    {
                        MessageTimestampFooter(
                            infoText = infoText,
                            contentColor = LocalContentColor.current,
                            showDeliveryStatus = sentByYou && !message.isDeleted,
                            isPendingSend = isPendingSend,
                            deliveryStatus = message.messageAppData.deliveryStatus,
                            pendingSince = message.userDate,
                        )
                    }
                },
            )
            return
        }
        is MessageContent.AgentUiAction -> {
            AgentUiActionBubble(
                descriptor = content.descriptor,
                authorName = message.displayName,
                sentByYou = sentByYou,
                modifier = modifier,
                onLongClick = onLongClick.takeUnless { displayOnly },
                onOpenCard = onClickMessageId.takeUnless { displayOnly },
            )
            return
        }
        is MessageContent.Poll -> {
            PollBubble(
                descriptor = content.descriptor,
                modifier = modifier,
                messageId = message.id.takeIf { !displayOnly },
                conversationId = message.conversationId.takeIf { !displayOnly },
                ownReactions = message.ownReactions,
                reactionSummary = message.reactionPreview,
                organizer = message.originalAuthor,
                onLongClick = onLongClick,
            )
            return
        }
        // Location renders as a self-contained typed bubble (like Event) so the generic text line —
        // which would duplicate the address (MessageMapper sets it to displayLabel) — is skipped, and
        // the bubble is Event-sized. Old payload-format messages (messageContent == null) fall through
        // to the media path instead.
        is MessageContent.Location -> {
            content.descriptor?.let { d ->
                val mapPayload = message.payloads?.firstOrNull {
                    it.key == ChatProtocol.PAYLOAD_KEY_LOCATION
                }
                val pIv = mapPayload?.iv?.bytes
                // One fused bubble: the map "card" stays neutral grey; only the user's caption section
                // takes the message-bubble background (blue when sent). The outer modifier supplies the
                // single rounded clip — the card sets the grey, the caption section sets the blue.
                val captionBg = if (sentByYou) HomebaseTheme.extendedColors.bubbleSentSurface
                else MaterialTheme.colorScheme.surfaceContainerHigh
                val captionContent = if (sentByYou) HomebaseTheme.extendedColors.bubbleSentOnSurface
                else MaterialTheme.colorScheme.onSurface
                // Same edited-aware footer text as a regular bubble (see messageInfoText below).
                val locInfoText = formatMessageTimestamp(message.userDate).let {
                    if (message.isEdited) "${stringResource(MR.string.chat_message_edited)} $it" else it
                }
                LocationPreviewCard(
                    descriptor = d,
                    fileId = message.fileId,
                    driveId = chatTargetDrive.alias,
                    payloadKey = ChatProtocol.PAYLOAD_KEY_LOCATION,
                    keyHeader = KeyHeader(pIv ?: ByteArray(16), message.keyHeader.aesKey),
                    previewThumbnail = mapPayload?.previewThumbnail?.toEmbeddedThumb(),
                    modifier = modifier
                        .widthIn(min = 240.dp, max = 320.dp)
                        .clip(RoundedCornerShape(16.dp)),
                    onLongPress = onLongClick,
                    liveControls = liveControls,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    createdAtMs = message.userDate.toEpochMilliseconds(),
                    timestamp = locInfoText,
                    captionBackgroundColor = captionBg,
                    captionContentColor = captionContent,
                    showTimestamp = showMessageFooter,
                    showDeliveryStatus = sentByYou && !message.isDeleted,
                    isPendingSend = isPendingSend,
                    deliveryStatus = message.messageAppData.deliveryStatus,
                    pendingSince = message.userDate,
                )
            }
            return
        }
        null -> Unit // fall through to text + media rendering
    }

    val filteredPayloads = message.payloads.mediaPayloads()
    val hasMedia = filteredPayloads.isNotEmpty()
    val isGallery = filteredPayloads.size >= 2
    val isLinkPreview = filteredPayloads.isSoloLinkPreview()
    // We store the result of the text layout to know where the last line ends
    var textLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }

    // Task F: collapse header-resident long bodies (< 7 KB, hasMore = false) that still
    // overflow a screenful, on mobile only. The expanded flag is hoisted above the
    // LazyColumn (LocalExpandedMessages) and keyed by uniqueId so it survives list
    // recomposition and scroll recycling — an expanded body stays expanded when a new
    // message arrives. Falls back to a local per-item flag when no host map is provided
    // (standalone bubble previews/tests), preserving the old behaviour there.
    val expandedMessages = LocalExpandedMessages.current
    var localBodyExpanded by remember(message.id) { mutableStateOf(false) }
    val bodyExpanded = expandedMessages?.get(message.id) ?: localBodyExpanded
    fun expandBody() {
        if (expandedMessages != null) expandedMessages[message.id] = true else localBodyExpanded = true
    }
    val isMobileDevice = usesTouchUx()
    // Desktop always shows the full body and never an expander.
    val bodyMaxLines = if (isMobileDevice && !bodyExpanded) CollapsedBodyMaxLines else Int.MAX_VALUE
    // Whether a "Read more" affordance is *eligible* for this bubble. This is deliberately
    // derived WITHOUT the post-layout textLayoutResult, so the chip's presence as a custom-
    // Layout child is stable across the first measure→layout pass. Whether the chip is
    // actually placed (and contributes height) is decided inside the Layout below from the
    // freshly-written textLayoutResult, in the SAME measure pass that produces it. Gating the
    // chip on textLayoutResult HERE instead would lag one frame behind onTextLayout: the
    // bubble would lay out without the chip, then grow by the chip's height a frame later —
    // the "bounce" seen as a clipped message scrolls into view.
    val canShowReadMore = !bodyExpanded && (message.hasMore || isMobileDevice)
    val pressInteractionSource = remember { MutableInteractionSource() }
    val isPressed by pressInteractionSource.collectIsPressedAsState()

    // Animatable controls the applied scale
    val scaleAnim = remember { Animatable(1f) }
    val isAnimatingLongPress = remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    val springSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()

    // Keep quick press feedback when not running the long-press animation
    LaunchedEffect(isPressed) {
        if (isAnimatingLongPress.value) return@LaunchedEffect
        if (isPressed) {
            scaleAnim.animateTo(0.96f, animationSpec = springSpec)
        } else {
            scaleAnim.animateTo(1f, animationSpec = springSpec)
        }
    }

    fun handleLongClick(action: () -> Unit = onLongClick) {
        if (isAnimatingLongPress.value) return
        isAnimatingLongPress.value = true
        coroutineScope.launch {
            try {
                action()
                scaleAnim.animateTo(0.94f, animationSpec = springSpec)
                scaleAnim.animateTo(1f, animationSpec = springSpec)
            } finally {
                isAnimatingLongPress.value = false
            }
        }
    }

    val bubbleTapGestures = Modifier.pointerInput(message.id, onDoubleClick != null) {
        detectTapGestures(
            onLongPress = { handleLongClick() },
            onDoubleTap = onDoubleClick?.let { react -> { _ -> react() } },
        )
    }
    // The link watcher makes the caption a hit target, hiding it from the overlay below, so it takes the overlay's gestures too.
    val captionModifier = Modifier
        .testTag(ChatBubbleTestTags.CAPTION)
        .ifTrue(usesTouchUx()) { bubbleTapGestures.longPressOverLinks(message.id) { handleLongClick() } }

    val onMediaLongPress: (PayloadDescriptor, Offset) -> Unit = { payload, _ ->
        handleLongClick { onMediaLongClick?.invoke(payload) ?: onLongClick() }
    }

    val timestamp = formatMessageTimestamp(message.userDate)
    val messageInfoText =
        if (message.isEdited) "${stringResource(MR.string.chat_message_edited)} $timestamp" else timestamp
    val hasReplyPreview = message.messageAppData.replyPreview != null
    val mediaOnly = remember(message.content, hasMedia, hasReplyPreview) { !message.content.hasContent() && hasMedia && !hasReplyPreview }
    val replyMediaOnly = remember(message.content, hasMedia, hasReplyPreview) { !message.content.hasContent() && hasMedia && hasReplyPreview }
    val emojiOnly = remember(message.content, hasMedia) { message.content.isEmojiContentOnly() && !hasMedia }

    // A media-only sticker message must float directly on the chat wallpaper, so its
    // transparent pixels show the background — not the bubble fill. Detect it the same
    // way MediaMessage does (solo, transparent image payload) and, when true, drop the
    // outer Surface fill/shape/elevation entirely and render it like an emoji-only
    // message (see StickerMessage). Non-sticker bubbles are unaffected.
    val isSticker = remember(filteredPayloads) {
        filteredPayloads.size == 1 &&
            (filteredPayloads[0].descriptorInfo() as? DescriptorContent.ImageFile)?.isSticker == true
    }
    val isStickerBubble = isSticker && mediaOnly
    val isCard = remember(filteredPayloads) {
        filteredPayloads.singleOrNull()?.isAudio() == true || filteredPayloads.any { it.rendersAsDocumentCard() }
    }

    val backgroundColor =
        if (emojiOnly) Color.Unspecified
        else if (sentByYou) HomebaseTheme.extendedColors.bubbleSentSurface
        else MaterialTheme.colorScheme.surfaceContainerHigh
    // Stickers float on the wallpaper like emoji-only, so their tucked timestamp uses the
    // same wallpaper-readable onSurface color rather than a sent-bubble tint.
    val contentColor =
        if (emojiOnly || isStickerBubble) MaterialTheme.colorScheme.onSurface
        else if (sentByYou) HomebaseTheme.extendedColors.bubbleSentOnSurface
        else MaterialTheme.colorScheme.onSurface

    val deletedText = stringResource(MR.string.chat_message_deleted)
    // Body markdown rendered (and search-highlighted) by the single ChatMarkdown
    // renderer below — no RichTextState round-trip, no separate highlight fork.
    // Strip richeditor's `<br>` empty-paragraph artifacts before rendering. A body like
    // "<br>\nhttps://…" — from an older/other-platform sender or the web client — is otherwise
    // swallowed whole by CommonMark's HTML-block rule (a line starting with `<br>` opens an HTML
    // block that runs until a blank line) and renders as a BLANK bubble on mobile, taking the URL
    // with it (#1104). Stripping leaves clean markdown mikepenz can render.
    val bodyText = if (message.isDeleted) deletedText else message.content.stripComposerLineBreakArtifacts()
    // A search query never applies to the system "deleted" placeholder.
    val effectiveSearchQuery = if (message.isDeleted) "" else searchQuery

    // When the body contains markdown BLOCK elements (headings, lists, quotes,
    // code blocks, tables, rules), ChatMarkdown renders the multi-node mikepenz
    // block Column. That Column re-fires layout on Desktop hover (links/hover),
    // and the timestamp-tucking custom Layout below reads a freshly-written
    // textLayoutResult during its own measure pass and force-remeasures children —
    // re-measuring the block Column from inside that pass throws
    // "layout state is not idle before measure starts". So a block body is routed
    // to a plain Column (timestamp placed below as a normal element) instead of
    // the custom Layout. Emoji-only, search, and the "deleted" placeholder always
    // render as a single stable Text, so they keep the custom Layout's last-line
    // timestamp tuck.
    val markdownCache = LocalChatMarkdownParseCache.current
    val bodyIsBlock = remember(markdownCache, bodyText, emojiOnly, effectiveSearchQuery, message.isDeleted) {
        !message.isDeleted &&
            !emojiOnly &&
            effectiveSearchQuery.isEmpty() &&
            markdownCache.get(bodyText).hasBlockElements
    }

    // The author name carries its own 4dp bottom padding, so the text row drops its top one
    // when the name is the element directly above it. The quote sits above the name in the
    // custom Layout below, but between the name and the text in the block Column.
    val authorAbutsText = authorName != null && !hasMedia
    val textTopPadding = if (authorAbutsText) 0.dp else 12.dp
    val blockTextTopPadding =
        if (authorAbutsText && message.messageAppData.replyPreview == null) 0.dp else 12.dp

    val shape = remember(sentByYou, clusterPosition, mediaOnly) {
        if (mediaOnly) RoundedCornerShape(Dimens.Message.cornerRadius)
        else messageBubbleShape(sentByYou, clusterPosition)
    }

    Surface(
        modifier = modifier
            .testTag(ChatBubbleTestTags.BUBBLE)
            // Capped on the bubble, not the gallery, so a block caption can't widen it past the images.
            .ifTrue(isGallery) { Modifier.widthIn(max = Dimens.MediaBubble.galleryMaxWidth) }
            .ifTrue(isLinkPreview) { Modifier.widthIn(max = Dimens.MediaBubble.linkPreviewMaxWidth) }
            .ifTrue(!isStickerBubble) { Modifier.clip(shape) }
            .ifTrue(supportsTouchGestures()) {
                Modifier.combinedClickable(
                    onClick = {},
                    onLongClick = { handleLongClick() },
                    onDoubleClick = onDoubleClick,
                    interactionSource = pressInteractionSource,
                    indication = null
                )
            }
            .graphicsLayer {
                scaleX = scaleAnim.value
                scaleY = scaleAnim.value
            },
        shape = if (isStickerBubble) RectangleShape else shape,
        color = if (isStickerBubble) Color.Transparent else backgroundColor,
    ) {
        Box {
            // Sits under the content and takes every tap the content itself doesn't claim
            // (plain body text is not a pointer-input node). It consumes the down, so the
            // Surface's combinedClickable above never sees a second tap — the double-tap
            // has to be handled here too, not only there.
            if (supportsTouchGestures()) {
                Box(modifier = Modifier.matchParentSize().then(bubbleTapGestures))
            }

            if (isStickerBubble && !message.isDeleted) {
                // Stickers render exactly like emoji-only messages: a bare image floating
                // on the wallpaper with a tucked, scrim-free timestamp. This deliberately
                // bypasses MediaMessage's media chrome and MediaWithTimestamp's gray
                // scrim — see StickerMessage. Non-sticker media-only messages fall through
                // to the unchanged path below.
                StickerMessage(
                    payloads = filteredPayloads.toPersistentList(),
                    decryptedFiles = decryptedFiles,
                    keyHeader = message.keyHeader,
                    driveId = chatTargetDrive.alias,
                    fileId = message.fileId,
                    messageId = message.id,
                    previewThumbnail = message.previewThumbnail,
                    messageInfoText = messageInfoText,
                    sentByYou = sentByYou,
                    isPendingSend = isPendingSend,
                    deliveryStatus = message.messageAppData.deliveryStatus,
                    contentColor = contentColor,
                    pendingSince = message.userDate,
                    showTimestamp = showMessageFooter,
                    onMediaClick = onMediaClick,
                    onMediaLongPress = { handleLongClick() },
                    onRequestDecryptedFile = onRequestDecryptedFile,
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                    downloadingFiles = downloadingFiles,
                    uploadStatus = uploadStatus,
                )
            } else if (mediaOnly && !message.isDeleted) {
                MediaWithTimestamp(
                    isCard = isCard,
                    showTimestamp = showMessageFooter,
                    messageInfoText = messageInfoText,
                    sentByYou = sentByYou,
                    isPendingSend = isPendingSend,
                    deliveryStatus = message.messageAppData.deliveryStatus,
                    contentColor = contentColor,
                    pendingSince = message.userDate,
                    modifier = Modifier.wrapContentWidth(),
                ) {
                    MediaMessage(
                        payloads = filteredPayloads.toPersistentList(),
                        fileId = message.fileId,
                        decryptedFiles = decryptedFiles,
                        keyHeader = message.keyHeader,
                        driveId = chatTargetDrive.alias,
                        previewThumbnail = message.previewThumbnail,
                        onMediaClick = onMediaClick,
                        onMediaLongPress = onMediaLongPress,
                        onMediaSecondaryPress = onMediaSecondaryPress,
                        onRequestDecryptedFile = onRequestDecryptedFile,
                        shape = RoundedCornerShape(Dimens.Message.cornerRadius),
                        sharedTransitionScope = sharedTransitionScope,
                        animatedVisibilityScope = animatedVisibilityScope,
                        messageId = message.id,
                        downloadingFiles = downloadingFiles,
                        uploadStatus = uploadStatus,
                        audioSender = voiceNoteSender,
                    )
                }
            } else if (replyMediaOnly && !message.isDeleted) {
                val reply = message.messageAppData.replyPreview!!
                Layout(
                    content = {
                        InlineReplyPreview(
                            replyPreview = reply,
                            sentByYou = sentByYou,
                            onClick = { onClickReply(reply) },
                            replyMessage = replyMessages[reply.replyUniqueId],
                            driveId = chatTargetDrive.alias,
                        )
                        MediaWithTimestamp(
                            isCard = isCard,
                            showTimestamp = showMessageFooter,
                            messageInfoText = messageInfoText,
                            sentByYou = sentByYou,
                            isPendingSend = isPendingSend,
                            deliveryStatus = message.messageAppData.deliveryStatus,
                            contentColor = contentColor,
                            pendingSince = message.userDate,
                        ) {
                            MediaMessage(
                                payloads = filteredPayloads.toPersistentList(),
                                fileId = message.fileId,
                                decryptedFiles = decryptedFiles,
                                keyHeader = message.keyHeader,
                                driveId = chatTargetDrive.alias,
                                previewThumbnail = message.previewThumbnail,
                                onMediaClick = onMediaClick,
                                onMediaLongPress = onMediaLongPress,
                                onMediaSecondaryPress = onMediaSecondaryPress,
                                onRequestDecryptedFile = onRequestDecryptedFile,
                                shape = RoundedCornerShape(0.dp),
                                sharedTransitionScope = sharedTransitionScope,
                                animatedVisibilityScope = animatedVisibilityScope,
                                messageId = message.id,
                                downloadingFiles = downloadingFiles,
                                uploadStatus = uploadStatus,
                                audioSender = voiceNoteSender,
                            )
                        }
                    },
                ) { measurables, constraints ->
                    // No captioned-image min-width floor here: the image itself only fills that
                    // floor when a caption is present, so flooring the bubble alone left the
                    // bubble background showing beside a narrow portrait. The quote ellipsizes.
                    val mediaPlaceable = measurables[1].measure(constraints.copy(minWidth = 0))
                    val width = mediaPlaceable.width
                    val replyPlaceable = measurables[0].measure(
                        constraints.copy(minWidth = width, maxWidth = width)
                    )
                    layout(width, replyPlaceable.height + mediaPlaceable.height) {
                        replyPlaceable.placeRelative(0, 0)
                        mediaPlaceable.placeRelative(0, replyPlaceable.height)
                    }
                }
            } else if (bodyIsBlock) {
                // BLOCK body path: the multi-node mikepenz block Markdown() Column
                // is interactive (links/hover) and re-fires layout on Desktop
                // hover. It must NOT be a child of the timestamp-tucking custom
                // Layout (which reads textLayoutResult mid-measure and
                // force-remeasures siblings) — that combination throws
                // "layout state is not idle before measure starts". So we stack
                // the same children in a plain Column and place the timestamp
                // below as a normal element. ChatMarkdown's block path reports no
                // textLayoutResult, so there is no last-line tuck to lose here:
                // this is exactly the below-placement the custom Layout already
                // falls back to when textLayoutResult is null.
                Column(modifier = Modifier.wrapContentWidth()) {
                    authorName?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelMedium,
                            color = authorColor ?: contentColor,
                            modifier = Modifier.padding(
                                start = 12.dp,
                                top = 8.dp,
                                end = 12.dp,
                                bottom = 4.dp,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    message.messageAppData.replyPreview?.let { reply ->
                        InlineReplyPreview(
                            replyPreview = reply,
                            sentByYou = sentByYou,
                            onClick = { onClickReply(reply) },
                            replyMessage = replyMessages[reply.replyUniqueId],
                            driveId = chatTargetDrive.alias,
                        )
                    }
                    if (hasMedia) {
                        // In the block-caption path the bubble sizes to its widest child (the
                        // caption), so the media fills that width edge-to-edge — otherwise a
                        // height-capped narrow image leaves a strip beside it. Applies to both a
                        // gallery and a single image; the caption below keeps its 12dp inset.
                        Box(modifier = Modifier.fillMaxWidth()) {
                            MediaMessage(
                                payloads = filteredPayloads.toPersistentList(),
                                decryptedFiles = decryptedFiles,
                                fileId = message.fileId,
                                driveId = chatTargetDrive.alias,
                                previewThumbnail = message.previewThumbnail,
                                onMediaClick = onMediaClick,
                                keyHeader = message.keyHeader,
                                shape = if (authorName == null && message.messageAppData.replyPreview == null) RoundedCornerShape(
                                    topStart = Dimens.Message.cornerRadius,
                                    topEnd = Dimens.Message.cornerRadius
                                ) else RoundedCornerShape(0.dp),
                                onMediaLongPress = onMediaLongPress,
                                onMediaSecondaryPress = onMediaSecondaryPress,
                                onRequestDecryptedFile = onRequestDecryptedFile,
                                sharedTransitionScope = sharedTransitionScope,
                                animatedVisibilityScope = animatedVisibilityScope,
                                messageId = message.id,
                                downloadingFiles = downloadingFiles,
                                uploadStatus = uploadStatus,
                                fillWidth = true,
                                hasCaption = true,
                                audioSender = voiceNoteSender,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.padding(
                            start = 12.dp, end = 12.dp, top = blockTextTopPadding, bottom = 12.dp,
                        ),
                    ) {
                        // No onTextLayout: the block renderer reports none, and the
                        // timestamp is placed below as its own row (next).
                        SelectableOnDesktop(enabled = !message.isDeleted) {
                            ChatMarkdown(
                                content = bodyText,
                                modifier = captionModifier,
                                color = contentColor,
                                style = MaterialTheme.typography.bodyLarge,
                                searchQuery = effectiveSearchQuery,
                                isCurrentSearchResult = isCurrentSearchResult,
                                mentions = mentionContext,
                                surface = backgroundColor,
                            )
                        }
                    }
                    if (message.hasMore && onShowMoreClick != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onShowMoreClick)
                        ) {
                            Text(
                                text = stringResource(MR.string.chat_message_read_more),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = contentColor,
                                modifier = Modifier.padding(
                                    start = 12.dp,
                                    end = 12.dp,
                                    top = 4.dp,
                                    bottom = 6.dp,
                                ),
                            )
                        }
                    }
                    MessageTimestampFooter(
                        visible = showMessageFooter,
                        infoText = messageInfoText,
                        contentColor = contentColor,
                        showDeliveryStatus = sentByYou && !message.isDeleted,
                        isPendingSend = isPendingSend,
                        deliveryStatus = message.messageAppData.deliveryStatus,
                        pendingSince = message.userDate,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 8.dp, end = 12.dp, bottom = 8.dp),
                    )
                }
            } else {
                // Note: If adding composables to Layout here, remember to update layout code to take new widget into account
                Column {
                    Layout(
                        content = {
                            authorName?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = authorColor ?: contentColor,
                                    modifier = Modifier.padding(
                                        start = 12.dp,
                                        top = 8.dp,
                                        end = 12.dp,
                                        bottom = 4.dp,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            // Inline reply preview if this message is a reply
                            message.messageAppData.replyPreview?.let { reply ->
                                InlineReplyPreview(
                                    replyPreview = reply,
                                    sentByYou = sentByYou,
                                    onClick = { onClickReply(reply) },
                                    replyMessage = replyMessages[reply.replyUniqueId],
                                    driveId = chatTargetDrive.alias,
                                )
                            }
                            if (hasMedia) {
                                // A gallery renders full-bleed (edge-to-edge). The
                                // custom Layout below clamps the caption to the media width,
                                // and the caption Row's own 12dp padding insets the text —
                                // so the images reach the bubble edges with no strip beside
                                // them. Stays one measurable, so the index math is unchanged.
                                Box {
                                    MediaMessage(
                                        payloads = filteredPayloads.toPersistentList(),
                                        decryptedFiles = decryptedFiles,
                                        fileId = message.fileId,
                                        driveId = chatTargetDrive.alias,
                                        previewThumbnail = message.previewThumbnail,
                                        onMediaClick = onMediaClick,
                                        keyHeader = message.keyHeader,
                                        shape = if (authorName == null && message.messageAppData.replyPreview == null) RoundedCornerShape(
                                            topStart = Dimens.Message.cornerRadius,
                                            topEnd = Dimens.Message.cornerRadius
                                        ) else RoundedCornerShape(0.dp),
                                        onMediaLongPress = onMediaLongPress,
                                        onMediaSecondaryPress = onMediaSecondaryPress,
                                        onRequestDecryptedFile = onRequestDecryptedFile,
                                        sharedTransitionScope = sharedTransitionScope,
                                        animatedVisibilityScope = animatedVisibilityScope,
                                        messageId = message.id,
                                        downloadingFiles = downloadingFiles,
                                        uploadStatus = uploadStatus,
                                        // Single media stays off fill: MediaMessage.fillsBubble would crop it to maxHeight.
                                        fillWidth = isGallery,
                                        // Floors a narrow single image to 240dp so the caption
                                        // clamp below can't collapse it to one char per line.
                                        hasCaption = true,
                                        audioSender = voiceNoteSender,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.padding(
                                    start = 12.dp, end = 12.dp,
                                    top = textTopPadding, bottom = 12.dp,
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (emojiOnly) {
                                    // Render emoji-only messages prominently
                                    val size = if (message.content.length <= 6) 56.sp else 42.sp
                                    Text(
                                        text = message.content.withEmojiFont(),
                                        onTextLayout = { textLayoutResult = it },
                                        fontSize = size,
                                        style = MaterialTheme.typography.displaySmall,
                                        color = contentColor
                                    )
                                } else {
                                    // Mirror the conversation-list preview's deleted marker
                                    // (MessageContentLabel: Block icon + the same string).
                                    // This icon (16dp) + the row's 4dp gap shift the text's
                                    // visual origin right; the timestamp-tuck Layout below adds
                                    // that same offset (leadingIconOffset) to lastLineEnd so the
                                    // tucked time clears the text instead of overlapping it.
                                    if (message.isDeleted) {
                                        Icon(
                                            imageVector = Icons.Default.Block,
                                            contentDescription = deletedText,
                                            modifier = Modifier.size(16.dp),
                                            tint = contentColor,
                                        )
                                    }
                                    SelectableOnDesktop(
                                        enabled = !message.isDeleted,
                                        linkAt = { textLayoutResult?.linkAt(it) },
                                    ) {
                                        ChatMarkdown(
                                            content = bodyText,
                                            modifier = captionModifier,
                                            color = contentColor,
                                            style = MaterialTheme.typography.bodyLarge,
                                            searchQuery = effectiveSearchQuery,
                                            isCurrentSearchResult = isCurrentSearchResult,
                                            mentions = mentionContext,
                                            surface = backgroundColor,
                                            maxLines = bodyMaxLines,
                                            overflow = TextOverflow.Ellipsis,
                                            onTextLayout = { textLayoutResult = it },
                                        )
                                    }
                                }
                            }
                            // Single custom-Layout slot for the one-way "Read more"
                            // affordance, kept as exactly ONE child so the
                            // textIndex/showMoreIndex/infoIndex math below stays UNCHANGED.
                            // Unifies the former "Show more" (payload spill) and "Read more"
                            // (inline line-cap) into one control: it shows whenever the body
                            // is incomplete (hasMore — a spilled DefaultPayload, ANY platform)
                            // OR clipped by the mobile line cap. Tapping downloads the spilled
                            // payload when present AND expands, in a single action — there is
                            // no collapse-back ("Read more" only).
                            //
                            // The chip is *composed* whenever it is eligible (canShowReadMore);
                            // whether it is actually placed and contributes height is decided in
                            // the Layout's measure pass from the freshly-written
                            // textLayoutResult. Composing it here on a layout-independent flag is
                            // what keeps the bubble from growing a frame after it appears.
                            Box(modifier = Modifier.fillMaxWidth()) {
                                if (canShowReadMore) {
                                    Text(
                                        text = stringResource(MR.string.chat_message_read_more),
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = contentColor,
                                        // The chip owns the tap: it fetches the spilled body
                                        // (when hasMore) and expands, and consumes the gesture
                                        // so it does NOT bubble up to the bubble's
                                        // combinedClickable / long-press overlay.
                                        modifier = Modifier
                                            .clickable {
                                                if (message.hasMore) onShowMoreClick?.invoke()
                                                expandBody()
                                            }
                                            .padding(
                                                start = 12.dp,
                                                end = 12.dp,
                                                top = 4.dp,
                                                bottom = 6.dp
                                            )
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .padding(start = 8.dp),
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.End,
                            ) {
                                // #814: keep this Row child present (the timestamp-tuck
                                // Layout indexes children by position) but hide its
                                // contents on non-terminal cluster bubbles.
                                if (showMessageFooter) {
                                    MomentSparkleIfInMoments()
                                    Text(
                                        text = messageInfoText,
                                        style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Content),
                                        color = contentColor.copy(alpha = 0.7f),
                                        modifier = Modifier.testTag(ChatBubbleTestTags.TIMESTAMP),
                                    )
                                    if (sentByYou && !message.isDeleted) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        DeliveryStatus(
                                            isPendingSend = isPendingSend,
                                            deliveryStatus = message.messageAppData.deliveryStatus,
                                            contentColor = contentColor.copy(alpha = 0.7f),
                                            pendingSince = message.userDate,
                                        )
                                    }
                                }
                            }
                        }
                    ) { measurables, constraints ->
                        // The deleted-message Block icon sits left of the body inside the text
                        // row (icon 16dp + the row's 4dp gap), shifting the text's visual origin
                        // right. lastLineRight is measured from the text's own origin, so add this
                        // offset to lastLineEnd below or the tucked timestamp overlaps the text.
                        val leadingIconOffset =
                            if (message.isDeleted) (16.dp + 4.dp).roundToPx() else 0

                        // Find MediaMessage index (after author and reply preview)
                        var mediaIndex = 0
                        if (authorName != null) mediaIndex++
                        val replyIndex =
                            if (message.messageAppData.replyPreview != null) mediaIndex else -1
                        if (message.messageAppData.replyPreview != null) mediaIndex++

                        val textIndex = if (hasMedia) mediaIndex + 1 else mediaIndex
                        val showMoreIndex = textIndex + 1
                        val infoIndex = showMoreIndex + 1

                        // Measure the media FIRST so a wide group-sender name (author, index 0)
                        // can be clamped to the media width — otherwise the name is measured at
                        // full width and widens a captioned image's bubble past the image, leaving
                        // a gap. Clamped, the name ellipsizes (maxLines=1). Each measurable is
                        // still measured exactly once.
                        val mediaPlaceable =
                            if (hasMedia) measurables[mediaIndex].measure(constraints) else null
                        val mediaWidth = mediaPlaceable?.width ?: 0

                        val placeables: MutableList<Placeable> = mutableListOf()
                        var authorWidth = 0

                        for (i in 0 until textIndex) {
                            if (i == replyIndex) continue
                            val placeable = when {
                                hasMedia && i == mediaIndex -> mediaPlaceable!!
                                authorName != null && i == 0 && mediaWidth > 0 ->
                                    measurables[i].measure(
                                        constraints.copy(minWidth = 0, maxWidth = mediaWidth)
                                    )
                                else -> measurables[i].measure(constraints)
                            }
                            placeables += placeable
                            if (authorName != null && i == 0) authorWidth = placeable.width
                        }

                        // Measure text content
                        val textPlaceable = measurables[textIndex].measure(
                            if (mediaWidth > 0) constraints.copy(
                                minWidth = mediaWidth,
                                maxWidth = mediaWidth
                            )
                            else constraints
                        )

                        // Measure show more text
                        val showMorePlaceable = measurables[showMoreIndex].measure(constraints)

                        // Measure info text
                        val infoPlaceable = measurables[infoIndex].measure(constraints)

                        // The 8dp gap is already the info Row's own start padding; a hidden
                        // footer is an empty Row and reserves nothing.
                        val infoReservation =
                            if (showMessageFooter) infoPlaceable.width + 12.dp.roundToPx() else 0

                        // Calculate potential final width BEFORE measuring reply
                        val layoutResult = textLayoutResult

                        // Decide read-more visibility HERE, from the layout result written
                        // during THIS measure pass (the body was measured just above), so a
                        // clipped body sizes the chip in on its first frame. hasMore is known
                        // pre-layout; the mobile line-cap case reads hasVisualOverflow off the
                        // fresh result. canShowReadMore (composition) guarantees the chip child
                        // exists whenever this is true, so we never place an absent child.
                        val showReadMore = !bodyExpanded &&
                            (message.hasMore || (isMobileDevice && layoutResult?.hasVisualOverflow == true))
                        val readMoreHeight = if (showReadMore) showMorePlaceable.height else 0

                        val rawPotentialFinalWidth: Int

                        if (layoutResult != null && layoutResult.lineCount > 0) {
                            val lastLineIndex = layoutResult.lineCount - 1
                            val lastLineRight = layoutResult.getLineRight(lastLineIndex)
                            val textRowPadding = 12.dp.roundToPx()
                            val availableWidth =
                                if (mediaWidth > 0) mediaWidth else constraints.maxWidth
                            val lastLineEnd = textRowPadding + leadingIconOffset + lastLineRight.toInt()
                            val fitsOnLastLine =
                                (lastLineEnd + infoReservation) <= availableWidth

                            rawPotentialFinalWidth = if (fitsOnLastLine) {
                                maxOf(
                                    mediaWidth,
                                    textPlaceable.width,
                                    (lastLineEnd + infoReservation),
                                    authorWidth
                                )
                            } else {
                                maxOf(
                                    mediaWidth,
                                    textPlaceable.width,
                                    infoPlaceable.width,
                                    authorWidth
                                )
                            }
                        } else {
                            rawPotentialFinalWidth =
                                maxOf(
                                    mediaWidth,
                                    textPlaceable.width,
                                    infoPlaceable.width,
                                    authorWidth
                                )
                        }

                        // The quote fills whatever exact width it is handed, so only its
                        // intrinsic reveals what the quoted content actually needs. A media
                        // bubble sizes to the media, which is never narrower than the floor.
                        val replyNaturalWidth =
                            if (replyIndex != -1 && mediaWidth == 0) {
                                measurables[replyIndex].maxIntrinsicWidth(Constraints.Infinity)
                            } else 0

                        // Clamp to the parent's bound. The reply re-measure below forces an exact
                        // width, so an unclamped value here would propagate any computation drift
                        // straight into a child measurement — turning a one-off mismeasure into a
                        // sustained layout-invalidation loop. The clamp guarantees convergence.
                        val potentialFinalWidth =
                            maxOf(rawPotentialFinalWidth, replyNaturalWidth)
                                .coerceAtMost(constraints.maxWidth)

                        // NOW measure reply with the correct width that accounts for info placement
                        val replyPlaceable = if (replyIndex != -1) measurables[replyIndex].measure(
                            constraints.copy(
                                minWidth = potentialFinalWidth,
                                maxWidth = potentialFinalWidth
                            )
                        ) else null
                        val replyWidth = replyPlaceable?.width ?: 0
                        val replyHeight = replyPlaceable?.height ?: 0

                        // Calculate final dimensions (now including reply width)
                        val finalWidth: Int
                        val finalHeight: Int
                        val infoX: Int
                        val infoY: Int

                        if (layoutResult != null && layoutResult.lineCount > 0) {
                            val lastLineIndex = layoutResult.lineCount - 1
                            val lastLineRight = layoutResult.getLineRight(lastLineIndex)
                            val textRowPadding = 12.dp.roundToPx()
                            val availableWidth =
                                if (mediaWidth > 0) mediaWidth else constraints.maxWidth
                            val lastLineEnd = textRowPadding + leadingIconOffset + lastLineRight.toInt()
                            val fitsOnLastLine =
                                (lastLineEnd + infoReservation) <= availableWidth

                            if (fitsOnLastLine) {
                                finalWidth = maxOf(
                                    mediaWidth,
                                    replyWidth,
                                    textPlaceable.width,
                                    (lastLineEnd + infoReservation),
                                    authorWidth
                                )
                                val lastLineBottom = layoutResult.getLineBottom(lastLineIndex)
                                infoY =
                                    placeables.sumOf { it.height } + replyHeight + lastLineBottom.toInt() +
                                        textTopPadding.roundToPx() + 4.dp.roundToPx() - infoPlaceable.height
                                infoX = finalWidth - infoPlaceable.width - textRowPadding
                                finalHeight =
                                    placeables.sumOf { it.height } +
                                            replyHeight +
                                            textPlaceable.height +
                                            readMoreHeight
                            } else {
                                finalWidth = maxOf(
                                    mediaWidth,
                                    replyWidth,
                                    textPlaceable.width,
                                    infoPlaceable.width,
                                    authorWidth
                                )
                                infoY =
                                    placeables.sumOf { it.height } + replyHeight + textPlaceable.height
                                infoX = finalWidth - infoPlaceable.width - textRowPadding
                                finalHeight =
                                    placeables.sumOf { it.height } +
                                            replyHeight +
                                            textPlaceable.height +
                                            readMoreHeight +
                                            infoPlaceable.height +
                                            8.dp.roundToPx() +
                                            4.dp.roundToPx()
                            }
                        } else {
                            finalWidth = maxOf(
                                mediaWidth,
                                replyWidth,
                                textPlaceable.width,
                                infoPlaceable.width,
                                authorWidth
                            )
                            infoY =
                                placeables.sumOf { it.height } + replyHeight + textPlaceable.height + readMoreHeight
                            infoX = finalWidth - infoPlaceable.width
                            finalHeight =
                                placeables.sumOf { it.height } + replyHeight + textPlaceable.height + readMoreHeight + infoPlaceable.height + 4.dp.roundToPx()
                        }

                        // Same containment as `potentialFinalWidth`: never report a width
                        // wider than the parent allows. A bubble that returns finalWidth >
                        // constraints.maxWidth makes the parent re-measure us, which can race
                        // with `textLayoutResult` updates and spin. Pull `infoX` back inside
                        // the clamped width so the timestamp stays visible in the rare case
                        // the clamp kicked in.
                        val clampedFinalWidth = finalWidth.coerceAtMost(constraints.maxWidth)
                        val clampedInfoX = infoX.coerceAtMost(clampedFinalWidth - infoPlaceable.width)
                        layout(clampedFinalWidth, finalHeight) {
                            var yPos = 0
                            replyPlaceable?.let {
                                it.placeRelative(0, yPos)
                                yPos += it.height
                            }

                            placeables.forEach { placeable ->
                                placeable.placeRelative(0, yPos)
                                yPos += placeable.height
                            }
                            textPlaceable.placeRelative(0, yPos)
                            yPos += textPlaceable.height

                            // Only place (and advance past) the chip when the measure pass
                            // above decided to show it; readMoreHeight in finalHeight/infoY
                            // matches this so the timestamp never overlaps an absent chip.
                            if (showReadMore) {
                                showMorePlaceable.placeRelative(0, yPos)
                                yPos += showMorePlaceable.height
                            }

                            infoPlaceable.placeRelative(clampedInfoX, infoY)
                        }
                    }
                }
            }
        }
    }
}

// A voice note or file card is not a photo: the dark scrim greys it and covers its buttons,
// so its time goes in a row below it, on the card's own surface.
@Composable
private fun MediaWithTimestamp(
    isCard: Boolean,
    messageInfoText: String,
    sentByYou: Boolean,
    isPendingSend: Boolean,
    deliveryStatus: Int,
    contentColor: Color,
    pendingSince: Instant?,
    showTimestamp: Boolean,
    modifier: Modifier = Modifier,
    media: @Composable () -> Unit,
) {
    if (isCard) {
        Column(modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
            media()
            if (showTimestamp) {
                val color = MaterialTheme.colorScheme.onSurfaceVariant
                MediaTimestampRow(
                    messageInfoText = messageInfoText,
                    sentByYou = sentByYou,
                    isPendingSend = isPendingSend,
                    deliveryStatus = deliveryStatus,
                    textColor = color,
                    statusColor = color,
                    pendingSince = pendingSince,
                    modifier = Modifier.align(Alignment.End).padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                )
            }
        }
    } else {
        Box(modifier = modifier) {
            media()
            if (showTimestamp) {
                Box(
                    modifier = Modifier.matchParentSize().align(Alignment.BottomStart)
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(40.dp)
                            .align(Alignment.BottomStart).background(
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.6f),
                                    )
                                )
                            ),
                    ) {
                        MediaTimestampRow(
                            messageInfoText = messageInfoText,
                            sentByYou = sentByYou,
                            isPendingSend = isPendingSend,
                            deliveryStatus = deliveryStatus,
                            textColor = HomebaseTheme.extendedColors.bubbleSentOnSurface.copy(alpha = 0.7f),
                            statusColor = contentColor.copy(alpha = 0.7f),
                            pendingSince = pendingSince,
                            modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaTimestampRow(
    messageInfoText: String,
    sentByYou: Boolean,
    isPendingSend: Boolean,
    deliveryStatus: Int,
    textColor: Color,
    statusColor: Color,
    pendingSince: Instant?,
    modifier: Modifier,
) {
    Row(
        modifier = modifier.testTag(ChatBubbleTestTags.TIMESTAMP),
        verticalAlignment = Alignment.Bottom,
    ) {
        MomentSparkleIfInMoments()
        Text(
            text = messageInfoText,
            style = MaterialTheme.typography.labelSmall.copy(textDirection = TextDirection.Content),
            color = textColor,
        )
        if (sentByYou) {
            Spacer(modifier = Modifier.width(4.dp))
            DeliveryStatus(
                isPendingSend = isPendingSend,
                deliveryStatus = deliveryStatus,
                contentColor = statusColor,
                pendingSince = pendingSince,
            )
        }
    }
}

// A link's own clickable consumes the down, so the bubble's long-press detectors never start over one:
// watch from the Initial pass, and once the press is long, eat the rest so the link doesn't open on release.
private fun Modifier.longPressOverLinks(key: Any?, onLongPress: () -> Unit) = pointerInput(key) {
    awaitEachGesture {
        val down = awaitFirstDown(pass = PointerEventPass.Initial)
        if (down.type != PointerType.Touch) return@awaitEachGesture
        val endedEarly = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            do {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
            } while (change != null && change.pressed && !change.isConsumed &&
                (change.position - down.position).getDistance() <= viewConfiguration.touchSlop)
        } != null
        if (endedEarly) return@awaitEachGesture
        onLongPress()
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            event.changes.forEach { it.consume() }
        } while (event.changes.any { it.pressed })
    }
}

internal class MessageTextMenu(val positionInRoot: Offset, val link: String?)

internal val LocalMessageTextMenu = compositionLocalOf<((MessageTextMenu) -> Unit)?> { null }

@Composable
internal fun SelectableOnDesktop(
    enabled: Boolean,
    linkAt: ((Offset) -> String?)? = null,
    content: @Composable () -> Unit,
) {
    if (!enabled || !usesPointerUx()) return content()
    val openMenu = LocalMessageTextMenu.current
    if (openMenu == null) {
        SelectionContainer(content = content)
    } else {
        SelectionContainerWithMenu(
            onContextMenu = { position, positionInRoot -> openMenu(MessageTextMenu(positionInRoot, linkAt?.invoke(position))) },
            content = content,
        )
    }
}

// Off a link, Copy link still offers the message's first link.
internal fun TextLayoutResult.linkAt(position: Offset): String? {
    val text = layoutInput.text
    val links = text.getLinkAnnotations(0, text.length).filter { it.item is LinkAnnotation.Url }
    // The caret offset lands after a character clicked on its trailing half.
    val caret = getOffsetForPosition(position)
    val char = listOf(caret, caret - 1).firstOrNull { it in text.indices && getBoundingBox(it).contains(position) }
    val link = char?.let { c -> links.firstOrNull { c in it.start until it.end } } ?: links.firstOrNull()
    return (link?.item as? LinkAnnotation.Url)?.url
}

/**
 * Build an [AnnotatedString] that highlights every case-insensitive occurrence of
 * [searchQuery] inside [plain] with a background [highlightColor]. Returns null when
 * the query is empty or produces no matches, so the caller can decide whether to skip
 * the highlight code path entirely.
 *
 * Every produced span end is clamped to `plain.length`. This is an invariant the
 * renderer relies on: a span whose end exceeds the drawn string triggers
 * `String.subSequence` inside Compose's text layout and crashes the main thread.
 */
internal fun buildSearchHighlightedText(
    plain: String,
    searchQuery: String,
    highlightColor: Color,
): AnnotatedString? {
    if (searchQuery.isEmpty()) return null
    val lowerQuery = searchQuery.lowercase()
    val lowerText = plain.lowercase()
    if (!lowerText.contains(lowerQuery)) return null
    return buildAnnotatedString {
        append(plain)
        var startIndex = 0
        while (true) {
            val idx = lowerText.indexOf(lowerQuery, startIndex)
            if (idx == -1) break
            val endIdx = (idx + lowerQuery.length).coerceAtMost(plain.length)
            addStyle(SpanStyle(background = highlightColor), idx, endIdx)
            startIndex = endIdx
        }
    }
}

internal fun messageBubbleShape(
    sentByYou: Boolean,
    clusterPosition: MessageClusterPosition,
    big: Dp = Dimens.Message.cornerRadius,
): RoundedCornerShape {
    val small = Dimens.Message.cornerCollapseRadius
    return if (sentByYou) {
        when (clusterPosition) {
            MessageClusterPosition.ALONE -> RoundedCornerShape(big)
            MessageClusterPosition.START -> RoundedCornerShape(big, big, small, big)
            MessageClusterPosition.MIDDLE -> RoundedCornerShape(big, small, small, big)
            MessageClusterPosition.END -> RoundedCornerShape(big, small, big, big)
        }
    } else {
        when (clusterPosition) {
            MessageClusterPosition.ALONE -> RoundedCornerShape(big)
            MessageClusterPosition.START -> RoundedCornerShape(big, big, big, small)
            MessageClusterPosition.MIDDLE -> RoundedCornerShape(small, big, big, small)
            MessageClusterPosition.END -> RoundedCornerShape(small, big, big, big)
        }
    }
}

@Composable
internal fun MomentSendingBubble(
    title: String,
    clusterPosition: MessageClusterPosition,
    sentAt: Instant,
    isPendingSend: Boolean,
    deliveryStatus: Int,
    modifier: Modifier = Modifier,
) {
    val contentColor = HomebaseTheme.extendedColors.bubbleSentOnSurface
    EventBubbleLayout(
        modifier = modifier,
        shape = remember(clusterPosition) { messageBubbleShape(true, clusterPosition) },
        containerColor = HomebaseTheme.extendedColors.bubbleSentSurface,
        contentColor = contentColor,
        icon = Icons.Outlined.AutoAwesome,
        iconTint = contentColor.copy(alpha = 0.72f),
        title = title,
        titleStyle = MaterialTheme.typography.bodyMedium,
        titleColor = contentColor,
        subtitle = null,
        trailing = null,
        footer = { footerColor ->
            MessageTimestampFooter(
                infoText = formatMessageTimestamp(sentAt),
                contentColor = footerColor,
                showDeliveryStatus = true,
                isPendingSend = isPendingSend,
                deliveryStatus = deliveryStatus,
                pendingSince = sentAt,
            )
        },
    )
}
