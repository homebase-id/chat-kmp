package id.homebase.chat.widget

import id.homebase.api.image.SendQuality
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohamedrejeb.richeditor.model.RichTextState
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.chat.conversationlist.ConversationListUiAction
import id.homebase.chat.conversationlist.ConversationListUiAction.CloseFullScreenOverlay
import id.homebase.chat.conversationlist.ConversationListUiAction.SaveFile
import id.homebase.chat.conversationlist.ConversationListUiAction.UnAttachFile
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.conversationlist.isChatListCapture
import id.homebase.chat.moments.MomentToggle
import id.homebase.chat.moments.canShareAsMoment
import id.homebase.chat.viewonce.ViewOnceIntroSheet
import id.homebase.chat.viewonce.ViewOnceToast
import id.homebase.chat.viewonce.rememberViewOnceComposerState
import id.homebase.core.util.toMessageMarkdown
import id.homebase.resources.MR
import id.homebase.resources.cd_send_to
import id.homebase.resources.chat_moment_caption_hint
import id.homebase.resources.chat_moment_destination
import id.homebase.resources.chat_moment_sharing
import id.homebase.resources.chat_moment_toggle
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AttachmentEditorHost(
    data: FullScreenOverlay.AttachmentData,
    sendQuality: SendQuality,
    textFieldState: RichTextState,
    revealed: Boolean,
    currentPage: Int,
    onPageChanged: (Int) -> Unit,
    onAddFile: () -> Unit,
    onAddImage: () -> Unit,
    onCameraClick: () -> Unit,
    onContentShown: () -> Unit,
    onUiAction: (ConversationListUiAction) -> Unit,
    onSend: (caption: String, viewOnce: Boolean) -> Unit,
    // Null: no Moment switch.
    onShareMoment: ((caption: String, quality: SendQuality) -> Unit)? = null,
    momentSendQuality: SendQuality = sendQuality,
    momentSharing: Boolean = false,
) {
    var captionEmojiPickerOpen by remember { mutableStateOf(false) }
    val viewOnceState = rememberViewOnceComposerState()
    val viewOnceEligible = isViewOnceEligible(data.attachments)
    LaunchedEffect(viewOnceEligible) { viewOnceState.onEligibilityChanged(viewOnceEligible) }
    val viewOnce = viewOnceState.requested && viewOnceEligible
    val momentMedia = remember(data.attachments) { canShareAsMoment(data.attachments) }
    val momentOffered = onShareMoment != null && !viewOnce && momentMedia
    var momentToggle by remember(momentOffered) { mutableStateOf(MomentToggle()) }
    val moment = momentOffered && momentToggle.on
    val narrowWindow = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } < WIDE_TOOL_ROW_WINDOW_WIDTH
    val viewOnceIsVideo = data.attachments.singleOrNull() is AttachmentPendingFile.FileVideo
    MediaAttachmentEditor(
        attachments = data.attachments,
        currentPage = currentPage,
        revealed = revealed,
        onContentShown = onContentShown,
        onPageChanged = onPageChanged,
        onSaveFile = { onUiAction(SaveFile(it)) },
        sendQuality = momentToggle.qualityFor(sendQuality),
        onSetSendQuality = {
            if (moment) momentToggle = MomentToggle(it)
            else onUiAction(ConversationListUiAction.SetSendQuality(it))
        },
        editingEnabled = !momentSharing,
        centerImageInPage = true,
        addMoreEnabled = !viewOnce && !momentSharing,
        onAddFile = onAddFile,
        onAddImage = onAddImage,
        onCameraClick = onCameraClick,
        onRemoveFile = { attachmentId ->
            onUiAction(UnAttachFile(data.conversationId, attachmentId))
        },
        onDismiss = { onUiAction(CloseFullScreenOverlay) },
        onCropImage = { attachmentId ->
            onUiAction(
                ConversationListUiAction.RequestCropAttachment(
                    data.conversationId, attachmentId,
                )
            )
        },
        onDrawImage = { attachmentId ->
            onUiAction(
                ConversationListUiAction.RequestDrawAttachment(
                    data.conversationId, attachmentId,
                )
            )
        },
        onTrimChange = { attachmentId, startMs, endMs ->
            onUiAction(
                ConversationListUiAction.ApplyTrimResult(
                    data.conversationId, attachmentId, startMs, endMs,
                )
            )
        },
        aboveStripOverlay = {
            ViewOnceToast(message = viewOnceState.toast, modifier = Modifier.align(Alignment.BottomCenter))
        },
        pagerTopEndSlot = {
            if (!data.isChatListCapture) Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .fillMaxWidth(0.6f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (moment) Icon(Icons.Filled.AutoAwesome, contentDescription = null)
                else Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = stringResource(MR.string.cd_send_to, data.conversationTitle),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (moment) stringResource(MR.string.chat_moment_destination, data.conversationTitle)
                    else data.conversationTitle,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        collapseSecondaryChrome = captionEmojiPickerOpen,
        qualityLabelShown = !(momentOffered && narrowWindow),
        toolRowEndSlot = {
            if (momentOffered) MomentSwitch(checked = moment, enabled = !momentSharing, narrow = narrowWindow) {
                momentToggle = momentToggle.toggled(momentSendQuality)
            }
        },
        fadeInChrome = data.isChatListCapture,
        bottomBar = {
            MessageTextFieldForAttachment(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                state = textFieldState,
                onSendMessage = {
                    val caption = textFieldState.toMessageMarkdown()
                    if (moment) onShareMoment?.invoke(caption, momentToggle.qualityFor(sendQuality))
                    else onSend(caption, viewOnce)
                },
                viewOnceToggle = remember(data.attachments, viewOnce, viewOnceState, viewOnceIsVideo, viewOnceEligible, moment) {
                    if (moment) null else viewOnceToggleFor(data.attachments, viewOnce) {
                        viewOnceState.toggle(viewOnceIsVideo, viewOnceEligible)
                    }
                },
                nextInsteadOfSend = data.isChatListCapture,
                inFlight = if (moment) momentSharing else null,
                inFlightDescription = stringResource(MR.string.chat_moment_sharing),
                placeholder = if (moment) stringResource(MR.string.chat_moment_caption_hint) else null,
                onEmojiPickerVisibilityChanged = { captionEmojiPickerOpen = it },
                onPasteImage = { imageBytes ->
                    onUiAction(
                        ConversationListUiAction.AttachClipboardImage(
                            data.conversationId, imageBytes,
                        )
                    )
                },
            )
        },
    )
    if (viewOnceState.showIntro) {
        ViewOnceIntroSheet(isVideo = viewOnceIsVideo, onDismiss = viewOnceState::dismissIntro)
    }
}

@Composable
private fun MomentSwitch(checked: Boolean, enabled: Boolean, narrow: Boolean, onToggle: () -> Unit) {
    val narrowLabelWidth = with(LocalDensity.current) { MOMENT_LABEL_NARROW_WIDTH.toDp() }
    Row(
        modifier = Modifier
            .heightIn(min = SEND_OPTION_HEIGHT)
            .clip(MaterialTheme.shapes.small)
            .toggleable(checked, enabled = enabled, role = Role.Switch) { onToggle() }
            .testTag(MOMENT_SWITCH_TAG),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (narrow) 4.dp else 8.dp),
    ) {
        Text(
            text = stringResource(MR.string.chat_moment_toggle),
            modifier = if (narrow) Modifier.widthIn(max = narrowLabelWidth) else Modifier,
            color = MaterialTheme.colorScheme.onSurface,
            style = if (narrow) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
        )
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

// Below this the tools, the quality's name and the switch don't fit on one line.
private val WIDE_TOOL_ROW_WINDOW_WIDTH = 600.dp
private val MOMENT_LABEL_NARROW_WIDTH = 60.sp
internal const val MOMENT_SWITCH_TAG = "momentToggle"
