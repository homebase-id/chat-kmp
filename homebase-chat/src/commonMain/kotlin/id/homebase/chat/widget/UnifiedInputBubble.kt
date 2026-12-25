package id.homebase.chat.widget

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import com.mohamedrejeb.richeditor.ui.material3.RichTextEditorDefaults
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import id.homebase.chat.data.MessageUiModel
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.util.getOdinIdColor
import id.homebase.core.util.usesPointerUx
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.chat_message_attachment_options
import id.homebase.resources.chat_message_edit_message
import id.homebase.resources.chat_send_chord_enter
import id.homebase.resources.chat_send_chord_shift_enter
import id.homebase.resources.chat_send_message_button
import kotlinx.collections.immutable.ImmutableList
import org.jetbrains.compose.resources.stringResource

private enum class BubbleFabAction { Confirm, Send, Attach }

@Composable
fun UnifiedInputBubble(
    replyToMessage: MessageUiModel?,
    replyToPayloadKey: String? = null,
    onDismissReply: () -> Unit,
    editExistingMode: Boolean,
    showSendButton: Boolean,
    isRecordingActive: Boolean,
    isSendingMessage: Boolean = false,
    enterSendsMessage: Boolean = false,
    onSendMessage: () -> Unit,
    onCancelEdit: () -> Unit,
    onAddAttachmentClick: () -> Unit,
    modifier: Modifier = Modifier,
    attachmentActions: ImmutableList<AttachmentAction>? = null,
    onAttachmentPopoverDismissed: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        // Left FAB: Cancel — only in edit mode
        AnimatedVisibility(
            visible = editExistingMode,
            enter = signalExpandHorizontally(),
            exit = signalShrinkHorizontally(),
        ) {
            Row {
                SingleLineSlot {
                    IconButton(
                        onClick = onCancelEdit,
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            contentColor = MaterialTheme.colorScheme.surface,
                        ),
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("cancel_fab"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(MR.string.cancel),
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
            }
        }

        // Bubble surface — 20dp radius matching Signal
        Surface(
            modifier = Modifier
                .weight(1f)
                .animateContentSize(
                    animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                ),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Column {
                // Reply preview — height reveal matching Signal's ValueAnimator
                val replyTransition = updateTransition(replyToMessage?.let { it to replyToPayloadKey }, label = "replyPreview")
                replyTransition.AnimatedVisibility(
                    visible = { it != null },
                    enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
                    exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
                ) {
                    // Exiting, the target is already null; shrink the reply that was showing.
                    (replyTransition.targetState ?: replyTransition.currentState)?.let { (reply, replyKey) ->
                        val odinColor = getOdinIdColor(
                            reply.originalAuthor?.domainName ?: "",
                        )
                        val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                        val resolvedAccent =
                            if (isDark) odinColor.darkTheme else odinColor.lightTheme
                        ReplyPreviewBar(
                            message = reply,
                            payloadKey = replyKey,
                            onDismiss = onDismissReply,
                            modifier = Modifier.padding(6.dp),
                            accentColor = resolvedAccent,
                        )
                    }
                }

                // Edit message label
                AnimatedVisibility(
                    visible = editExistingMode,
                    enter = signalFadeIn(),
                    exit = signalFadeOut(),
                ) {
                    Row(
                        modifier = Modifier
                            .padding(start = 12.dp, top = 8.dp, end = 12.dp)
                            .testTag("edit_message_label"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text(
                            text = stringResource(MR.string.chat_message_edit_message),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                // Input content slot
                content()
            }
        }

        // Right FAB — fades out during recording, cross-fades between icons
        AnimatedVisibility(
            visible = !isRecordingActive,
            enter = signalFadeIn(),
            exit = signalFadeOut(),
        ) {
            Row {
                Spacer(modifier = Modifier.width(8.dp))

                val fabToggleIn = signalToggleIn()
                val fabToggleOut = signalToggleOut()
                val fabAction = when {
                    editExistingMode -> BubbleFabAction.Confirm
                    showSendButton -> BubbleFabAction.Send
                    else -> BubbleFabAction.Attach
                }
                val fabClick = if (fabAction == BubbleFabAction.Attach)
                    onAddAttachmentClick else onSendMessage
                val fabEnabled = when (fabAction) {
                    BubbleFabAction.Attach -> true
                    else -> !isSendingMessage
                }
                val fabTestTag = when (fabAction) {
                    BubbleFabAction.Confirm -> "confirm_fab"
                    BubbleFabAction.Send -> "send_fab"
                    BubbleFabAction.Attach -> "attachment_fab"
                }
                SingleLineSlot {
                    SendChordTooltip(
                        enabled = fabAction == BubbleFabAction.Send,
                        enterSendsMessage = enterSendsMessage,
                        otherwise = stringResource(MR.string.chat_message_attachment_options)
                            .takeIf { fabAction == BubbleFabAction.Attach },
                    ) {
                        AttachmentPopoverButton(
                            actions = attachmentActions.takeIf { fabAction == BubbleFabAction.Attach },
                            alignToEnd = true,
                            onClick = fabClick,
                            onPopoverDismissed = onAttachmentPopoverDismissed,
                            enabled = fabEnabled,
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = HomebaseTheme.extendedColors.bubbleSentSurface,
                                contentColor = HomebaseTheme.extendedColors.bubbleSentOnSurface,
                            ),
                            modifier = Modifier
                                .size(40.dp)
                                .testTag(fabTestTag),
                        ) {
                            AnimatedContent(
                                targetState = fabAction,
                                transitionSpec = { fabToggleIn togetherWith fabToggleOut },
                                label = "fab_icon_toggle",
                            ) { action ->
                                Icon(
                                    imageVector = when (action) {
                                        BubbleFabAction.Confirm -> Icons.Filled.Check
                                        BubbleFabAction.Send -> Icons.AutoMirrored.Filled.Send
                                        BubbleFabAction.Attach -> Icons.Default.Add
                                    },
                                    contentDescription = when (action) {
                                        BubbleFabAction.Attach -> stringResource(MR.string.chat_message_attachment_options)
                                        else -> stringResource(MR.string.chat_send_message_button)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// The row is bottom-aligned so the buttons stay at the last line as the field grows; this band centres them on a single line.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SingleLineSlot(content: @Composable () -> Unit) {
    Box(Modifier.height(RichTextEditorDefaults.MinHeight), contentAlignment = Alignment.Center) { content() }
}

/** Always wraps, so toggling it never remounts the button it decorates. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SendChordTooltip(
    enabled: Boolean,
    enterSendsMessage: Boolean,
    otherwise: String? = null,
    content: @Composable () -> Unit,
) {
    // A compile-time constant, so the wrapper is still permanent wherever a tooltip can appear.
    if (!usesPointerUx()) {
        content()
        return
    }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
            TooltipAnchorPosition.Above,
        ),
        tooltip = {
            val text = if (enabled) {
                stringResource(
                    if (enterSendsMessage) MR.string.chat_send_chord_enter
                    else MR.string.chat_send_chord_shift_enter
                )
            } else {
                otherwise
            }
            if (text != null) PlainTooltip { Text(text) }
        },
        state = rememberTooltipState(isPersistent = false),
        enableUserInput = enabled || otherwise != null,
    ) {
        content()
    }
}
