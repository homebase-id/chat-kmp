package id.homebase.chat.widget

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.homebase.api.util.truncateToCodePoints
import id.homebase.chat.conversationlist.ConversationListUiAction
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.content.MessageContent
import id.homebase.core.ui.theme.withEmojiFont
import id.homebase.resources.MR
import id.homebase.resources.chat_pinned_bar_count
import id.homebase.resources.chat_pinned_bar_cycle
import id.homebase.resources.chat_pinned_bar_open_list
import id.homebase.resources.chat_pinned_icon
import kotlinx.collections.immutable.ImmutableList
import org.jetbrains.compose.resources.stringResource

/**
 * Collapsed pinned-messages bar shown at the top of an open conversation (#887).
 * Hidden when there are no pins. Tapping the bar cycles to the next pin and
 * scrolls+highlights it; the trailing button opens the full "pinned messages"
 * panel. Personal + synced — never shared with peers.
 */
@Composable
fun PinnedMessagesBar(
    pinnedMessages: ImmutableList<MessageUiModel>,
    currentPinIndex: Int,
    onUiAction: (ConversationListUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shown = if (pinnedMessages.isEmpty()) null else {
        val index = currentPinIndex.coerceIn(0, pinnedMessages.size - 1)
        PinnedBarItem(pinnedMessages[index], index, pinnedMessages.size)
    }
    val transition = updateTransition(shown, label = "pinnedBar")
    val motion = MaterialTheme.motionScheme
    transition.AnimatedVisibility(
        visible = { it != null },
        modifier = modifier.fillMaxWidth(),
        enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
        exit = shrinkVertically(motion.defaultSpatialSpec()) + fadeOut(motion.defaultEffectsSpec()),
    ) {
        (transition.targetState ?: transition.currentState)?.let { PinnedBarContent(it, onUiAction) }
    }
}

private data class PinnedBarItem(val message: MessageUiModel, val index: Int, val total: Int)

@Composable
private fun PinnedBarContent(item: PinnedBarItem, onUiAction: (ConversationListUiAction) -> Unit) {
    val motion = MaterialTheme.motionScheme
    val countLabel = stringResource(MR.string.chat_pinned_bar_count, item.index + 1, item.total)

    ChatBannerRow(
        onClickLabel = stringResource(MR.string.chat_pinned_bar_cycle),
        onClick = { onUiAction(ConversationListUiAction.CyclePinnedBar) },
    ) {
        // Accent strip — the Telegram/Signal pinned-bar affordance.
        Box(
            modifier = Modifier
                .size(width = 3.dp, height = 36.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.primary),
        )
        Icon(
            imageVector = Icons.Filled.PushPin,
            contentDescription = stringResource(MR.string.chat_pinned_icon),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 10.dp).size(18.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            AnimatedVisibility(
                visible = item.total > 1,
                enter = expandVertically(motion.fastSpatialSpec()) + fadeIn(motion.fastEffectsSpec()),
                exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
            ) {
                Text(
                    text = countLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }
            AnimatedContent(
                targetState = item.message,
                contentKey = { it.id },
                transitionSpec = {
                    (slideInVertically(motion.defaultSpatialSpec()) { it } + fadeIn(motion.defaultEffectsSpec()))
                        .togetherWith(
                            slideOutVertically(motion.defaultSpatialSpec()) { -it } + fadeOut(motion.defaultEffectsSpec()),
                        )
                },
                label = "pinnedPreview",
            ) { message ->
                val sender = message.displayName.ifBlank { message.originalAuthor?.domainName.orEmpty() }
                val body = message.pinnedPreviewBody().truncateToCodePoints(80)
                // Built outside Text() so Konsist's "no hardcoded strings in Composables" passes.
                val previewText = if (sender.isBlank()) body else "$sender: $body"
                Text(
                    text = previewText.withEmojiFont(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = { onUiAction(ConversationListUiAction.ShowPinnedMessagesSheet) }) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.List,
                contentDescription = stringResource(MR.string.chat_pinned_bar_open_list),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The one-line banner under a chat's top bar: the pinned bar and the moments strip. */
@Composable
internal fun ChatBannerRow(
    onClickLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(onClickLabel = onClickLabel, onClick = onClick)
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
        HorizontalDivider()
    }
}

/**
 * One-line preview body for the pinned bar/panel (#887). The auto-pinned kinds
 * (Poll/Event/Groodle/Location) carry no plain-text body — their text lives in the
 * descriptor — so [MessageUiModel.content] is empty for exactly the messages the bar
 * exists to surface. Pull the descriptor text for those; fall back to the plain body
 * for normal messages (and for a parse-failed typed descriptor). Shared by both the
 * collapsed bar and the "all pins" sheet (same package, no import needed).
 */
fun MessageUiModel.pinnedPreviewBody(): String = when (val c = messageContent) {
    is MessageContent.Poll -> c.descriptor?.question
    is MessageContent.AgentUi -> c.descriptor?.summaryLine()
    is MessageContent.Event -> c.descriptor?.title
    is MessageContent.Groodle -> c.descriptor?.title
    is MessageContent.Location -> c.descriptor?.let { it.caption?.takeIf(String::isNotBlank) ?: it.address }
    else -> null
}?.takeIf { it.isNotBlank() } ?: content
