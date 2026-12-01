package id.homebase.core.widget

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddReaction
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.unit.sp
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.files.reactions.ReactionContent
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.core.emoji.EmojiNormalization.containsEmoji
import id.homebase.core.emoji.EmojiNormalization.distinctByEmoji
import id.homebase.core.haptics.HapticEvent
import id.homebase.core.haptics.rememberHaptics
import id.homebase.resources.MR
import id.homebase.resources.chat_message_emoji_options
import id.homebase.resources.chat_message_reaction
import id.homebase.core.ui.theme.withEmojiFont
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.compose.resources.stringResource

@Composable
fun ReactionList(
    modifier: Modifier = Modifier,
    reactionSummary: ReactionSummary,
    onReactionClick: () -> Unit,
    onAddEmoji: (() -> Unit)? = null,
    /**
     * Emojis the current user has reacted with on this message (from
     * `MessageUiModel.ownReactions`). Each emoji slice rendered in the merged pill
     * gets a tinted background when its emoji matches one of these — others'
     * reactions stay neutral. Pass an empty list to disable highlighting.
     */
    ownReactions: ImmutableList<String> = persistentListOf(),
) {
    val allReactions = remember(reactionSummary) {
        reactionSummary.reactions.entries.mapNotNull { entry ->
            extractEmoji(entry.value.reactionContent)?.let { emoji -> emoji to entry.value.count }
        }
    }
    if (allReactions.isEmpty()) return

    val totalCount = remember(allReactions) { allReactions.sumOf { it.second } }

    var animatePop by remember { mutableStateOf(false) }
    val prevCount = remember { mutableIntStateOf(totalCount) }
    val scale = animateFloatAsState(
        targetValue = if (animatePop) 1.15f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        finishedListener = { animatePop = false },
    )
    LaunchedEffect(totalCount) {
        if (totalCount != prevCount.intValue) {
            animatePop = true
        }
        prevCount.intValue = totalCount
    }

    // Cap at 7 emojis with a fixed `take`. Earlier revisions read `BoxWithConstraints.maxWidth`
    // during composition to compute a dynamic `fitCount` keyed into a `remember(...)` slice — that
    // pattern produced an ANR on 1.3.1388 when measure-time width feedback caused a layout
    // invalidation loop. A static cap removes the parent-width feedback edge entirely; on
    // bubbles too narrow for the full pill, the Surface clips visually, which is acceptable.
    val displayEmojis = remember(allReactions) { allReactions.take(7) }

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                }
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onReactionClick),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                displayEmojis.forEach { (emoji, _) ->
                    val isOwn = ownReactions.containsEmoji(emoji)
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (isOwn) MaterialTheme.colorScheme.primaryContainer
                                else Color.Transparent
                            )
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = emoji.withEmojiFont(),
                            fontSize = 16.sp,
                            color = if (isOwn) MaterialTheme.colorScheme.onPrimaryContainer
                            else Color.Unspecified,
                        )
                    }
                }
                if (totalCount > 1) {
                    Text(
                        text = totalCount.toString(),
                        fontSize = 13.sp,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 2.dp, end = 2.dp),
                    )
                }
            }
        }
        if (onAddEmoji != null) {
            AddReactionChip(onClick = onAddEmoji)
        }
    }
}

private fun extractEmoji(reactionContent: String): String? {
    return try {
        val emoji = OdinSystemSerializer.deserialize<ReactionContent>(reactionContent).emoji
        // A leading underscore marks a machine reaction (e.g. a Groodle vote code
        // like "_1Y") that is not meant to be rendered as an emoji. Its own kind's
        // bubble surfaces it; the generic reaction pill ignores it.
        if (emoji.startsWith('_')) null else emoji
    } catch (_: Exception) {
        null
    }
}

private val BaseQuickReactions = listOf("❤️", "👍", "👎", "😂", "😮", "😢")
private const val QUICK_REACTION_COUNT = 6

fun quickReactions(userDefaults: List<String>): List<String> =
    (userDefaults + BaseQuickReactions).distinctByEmoji().take(QUICK_REACTION_COUNT)

/**
 * Horizontal reaction menu displaying common emoji reactions.
 *
 * Shows a scrollable row of emoji buttons that can be selected to add a reaction to a message.
 * Automatically dismisses when an emoji is selected.
 *
 * @param userDefaultReactions Recent reactions, shown first.
 * @param ownReactions Emojis the current user has already reacted to this message with.
 *                     Matching chips are tinted to indicate a tap will remove that reaction.
 * @param onSelect Callback invoked when user selects an emoji reaction
 * @param onShowAllEmojis Callback invoked when emoji full selector should be shown
 */
@Composable
fun ReactionMenu(
    modifier: Modifier = Modifier,
    userDefaultReactions: ImmutableList<String> = persistentListOf(),
    ownReactions: ImmutableList<String> = persistentListOf(),
    onSelect: (String) -> Unit,
    onShowAllEmojis: () -> Unit,
    backgroundModifier: Modifier = Modifier,
    emojiModifier: (index: Int) -> Modifier = { Modifier },
) {
    val reactions = quickReactions(userDefaultReactions)
    val scrollState = rememberScrollState()
    val haptics = rememberHaptics()

    // The background is a sibling, not the parent, so fading it doesn't also fade the emoji.
    Box(
        modifier = modifier
            .wrapContentWidth()
            .padding(top = 4.dp),
    ) {
        Surface(
            modifier = backgroundModifier.matchParentSize(),
            shape = RoundedCornerShape(12.dp),
            shadowElevation = 4.dp,
            tonalElevation = 4.dp,
        ) {}
        Row(
            modifier = Modifier
                .horizontalScroll(scrollState)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            reactions.forEachIndexed { index, emoji ->
                val isOwn = ownReactions.containsEmoji(emoji)
                Surface(
                    shape = CircleShape,
                    color = if (isOwn) MaterialTheme.colorScheme.primaryContainer
                    else Color.Transparent,
                    modifier = emojiModifier(index)
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable {
                            haptics.perform(HapticEvent.Confirm)
                            onSelect(emoji)
                        }
                        .let { if (isOwn) it.testTag("reaction_chip_own") else it },
                ) {
                    Box(
                        modifier = Modifier.size(40.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = emoji.withEmojiFont(),
                            fontSize = 24.sp,
                        )
                    }
                }
            }
            IconButton(
                onClick = onShowAllEmojis,
                modifier = emojiModifier(reactions.size).size(40.dp).testTag("emoji_options_button")
            ) {
                Icon(
                    Icons.Default.MoreHoriz,
                    contentDescription = stringResource(MR.string.chat_message_emoji_options),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}


// Not a DropdownMenu: its container would box the pill a second time.
@Composable
fun ReactionMenuPopup(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    ownReactions: ImmutableList<String>,
    onSelect: (String) -> Unit,
    onShowAllEmojis: () -> Unit,
    userDefaultReactions: ImmutableList<String> = persistentListOf(),
    focusable: Boolean = true,
    modifier: Modifier = Modifier,
) {
    if (!expanded) return
    Popup(
        popupPositionProvider = AboveAnchor,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = focusable),
    ) {
        ReactionMenu(
            modifier = modifier,
            userDefaultReactions = userDefaultReactions,
            ownReactions = ownReactions,
            onSelect = onSelect,
            onShowAllEmojis = onShowAllEmojis,
        )
    }
}

private object AboveAnchor : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val start = if (layoutDirection == LayoutDirection.Ltr) anchorBounds.left
        else anchorBounds.right - popupContentSize.width
        val x = start.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val above = anchorBounds.top - popupContentSize.height
        return IntOffset(x, if (above >= 0) above else anchorBounds.bottom)
    }
}


@Composable
fun ReactionIcon(
    emoji: String,
    count: Int,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .padding(2.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = emoji.withEmojiFont(),
                fontSize = 14.sp,
                style = MaterialTheme.typography.bodyMedium
            )
            if (count > 1) {
                Text(
                    text = count.toString(),
                    fontSize = 12.sp,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun AddReactionChip(
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .padding(2.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
        )
    ) {
        Icon(
            imageVector = Icons.Default.AddReaction,
            contentDescription = stringResource(MR.string.chat_message_reaction),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp).size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}