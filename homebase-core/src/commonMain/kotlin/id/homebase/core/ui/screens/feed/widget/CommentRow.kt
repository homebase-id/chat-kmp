package id.homebase.core.ui.screens.feed.widget

import id.homebase.core.config.FEED_APP
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.payload.PeerFileRef
import id.homebase.chat.widget.ChatMarkdown
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.core.feed.services.emojiCounts
import id.homebase.core.ui.screens.moments.widget.MomentMediaGallery
import id.homebase.core.util.formatTimestamp
import id.homebase.core.util.onSecondaryPress
import id.homebase.core.util.onSecondaryPressAt
import id.homebase.core.util.supportsHoverActions
import id.homebase.core.widget.EmojiSelectorDialog
import id.homebase.core.widget.ReactionMenuPopup
import id.homebase.core.widget.WithTooltip
import id.homebase.core.widget.keepSnackbarsAbove
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.delete
import id.homebase.resources.edit
import id.homebase.resources.feed_comment_delete_confirm
import id.homebase.resources.feed_comment_like
import id.homebase.resources.feed_comment_other_reactions
import id.homebase.resources.feed_comment_reply
import id.homebase.resources.feed_comment_time
import id.homebase.resources.feed_post_block
import id.homebase.resources.feed_post_detail_more_actions
import id.homebase.resources.feed_post_react
import id.homebase.resources.save
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

@Composable
internal fun CommentRow(
    comment: PostCommentItem,
    displayName: String,
    isReply: Boolean,
    isMine: Boolean,
    canReply: Boolean,
    canReact: Boolean,
    isEditing: Boolean,
    onToggleReaction: (String) -> Unit,
    onReply: () -> Unit,
    onStartEdit: () -> Unit,
    onSaveEdit: (String) -> Unit,
    onCancelEdit: () -> Unit,
    onDelete: () -> Unit,
    onBlock: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val author = comment.originalAuthor ?: comment.senderOdinId
    val hasActions = (isMine || onBlock != null) && !isEditing
    var menuOpen by remember { mutableStateOf(false) }
    // Kept through dismissal so the closing menu fades where it opened.
    var menuFrom by remember { mutableStateOf(MenuFrom.Row) }
    var clickAt by remember { mutableStateOf(DpOffset.Zero) }
    var confirmDelete by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val moreActionsLabel = stringResource(MR.string.feed_post_detail_more_actions)
    val openMenu = { from: MenuFrom ->
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        confirmDelete = false
        menuFrom = from
        menuOpen = true
    }
    val pointer = remember { supportsHoverActions() }
    val rowHover = remember { MutableInteractionSource() }
    val rowHovered by rowHover.collectIsHoveredAsState()

    val commentMenu: @Composable (MenuFrom) -> Unit = { from ->
        DropdownMenu(
            expanded = menuOpen && menuFrom == from,
            onDismissRequest = { menuOpen = false },
            // Without focus the popup stayed open through taps outside while hosted in the modal sheet.
            properties = PopupProperties(focusable = true),
        ) {
            if (confirmDelete) {
                Text(
                    text = stringResource(MR.string.feed_comment_delete_confirm),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .widthIn(max = 280.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
                // Cancel takes the slot Delete just held, so a double tap can't confirm.
                DropdownMenuItem(
                    text = { Text(stringResource(MR.string.cancel)) },
                    onClick = { menuOpen = false },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(MR.string.delete)) },
                    leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                    colors = MenuDefaults.itemColors(
                        textColor = MaterialTheme.colorScheme.error,
                        leadingIconColor = MaterialTheme.colorScheme.error,
                    ),
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            } else {
                if (isMine) {
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.string.edit)) },
                        leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onStartEdit()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.string.delete)) },
                        leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                        onClick = { confirmDelete = true },
                    )
                }
                onBlock?.let { block ->
                    DropdownMenuItem(
                        text = { Text(stringResource(MR.string.feed_post_block)) },
                        leadingIcon = { Icon(Icons.Outlined.Block, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            block()
                        },
                    )
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxWidth().hoverable(rowHover)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (hasActions) {
                        Modifier
                            .pointerInput(Unit) { detectTapGestures(onLongPress = { openMenu(MenuFrom.Row) }) }
                            // A mouse has no long-press habit; right-click is where desktop and web users look.
                            .onSecondaryPressAt {
                                clickAt = it
                                openMenu(MenuFrom.Pointer)
                            }
                            // Merged so screen readers focus the comment as one node that carries the action.
                            .semantics(mergeDescendants = true) {
                                onLongClick(label = moreActionsLabel) { openMenu(MenuFrom.Row); true }
                            }
                    } else {
                        Modifier
                    },
                )
                .padding(start = if (isReply) 60.dp else 16.dp, end = 4.dp, top = 8.dp),
        ) {
            if (author != null) {
                IdentityAvatar(
                    odinId = author,
                    displayName = displayName,
                    options = AvatarOptions(size = if (isReply) 24.dp else 32.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = stringResource(
                            MR.string.feed_comment_time,
                            formatTimestamp(Instant.fromEpochMilliseconds(comment.createdMs)),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }

                if (isEditing) {
                    CommentEditor(initial = comment.body, onSave = onSaveEdit, onCancel = onCancelEdit)
                } else {
                    if (comment.body.isNotBlank()) {
                        ChatMarkdown(
                            content = comment.body,
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    CommentMedia(comment = comment)
                    if (canReply) {
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable(role = Role.Button, onClick = onReply)
                                .heightIn(min = 48.dp)
                                .padding(end = 16.dp),
                        ) {
                            Text(
                                text = stringResource(MR.string.feed_comment_reply),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.heightIn(min = 8.dp))
                    }
                }
            }

            // With a pointer the hover button has its own slot, so it never covers or shifts the text.
            if (pointer && hasActions) {
                Box(Modifier.size(48.dp)) {
                    commentMenu(MenuFrom.Button)
                    if (rowHovered) {
                        WithTooltip(moreActionsLabel) {
                            IconButton(onClick = { openMenu(MenuFrom.Button) }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = moreActionsLabel)
                            }
                        }
                    }
                }
            }

            CommentReactions(
                summary = comment.reactionPreview,
                ownReactions = comment.ownReactions,
                canReact = canReact && !isEditing,
                onToggleReaction = onToggleReaction,
            )
        }

        commentMenu(MenuFrom.Row)
        // A zero-size anchor at the click, so the menu's own flip above keeps it at the pointer.
        Box(Modifier.offset(clickAt.x, clickAt.y)) { commentMenu(MenuFrom.Pointer) }
    }
}

private enum class MenuFrom { Row, Pointer, Button }

@Composable
private fun CommentEditor(
    initial: String,
    onSave: (String) -> Unit,
    onCancel: () -> Unit,
) {
    // Saveable: a lazy row scrolled off or collapsed away is disposed, and the draft with it.
    var draft by rememberSaveable { mutableStateOf(initial) }
    OutlinedTextField(
        value = draft,
        onValueChange = { draft = it },
        textStyle = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .keepSnackbarsAbove(),
    )
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onCancel) { Text(stringResource(MR.string.cancel)) }
        TextButton(onClick = { onSave(draft) }, enabled = draft.isNotBlank()) {
            Text(stringResource(MR.string.save))
        }
    }
}

private class CommentTallies(val hearts: Int, val otherGlyphs: String, val otherTotal: Int)

private fun ReactionSummary?.commentTallies(): CommentTallies {
    val byEmoji = emojiCounts()
    val others = (byEmoji - FeedHeart).entries.sortedByDescending { it.value }
    return CommentTallies(
        hearts = byEmoji[FeedHeart] ?: 0,
        otherGlyphs = others.take(3).joinToString(separator = "") { it.key },
        otherTotal = others.sumOf { it.value },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CommentReactions(
    summary: ReactionSummary?,
    ownReactions: List<String>,
    canReact: Boolean,
    onToggleReaction: (String) -> Unit,
) {
    val tallies = remember(summary) { summary.commentTallies() }
    if (!canReact && tallies.hearts == 0 && tallies.otherTotal == 0) return

    val liked = FeedHeart in ownReactions
    var quickMenu by remember { mutableStateOf(false) }
    var fullPicker by remember { mutableStateOf(false) }
    val scale = remember { Animatable(1f) }
    val bounce = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val scope = rememberCoroutineScope()
    val ownImmutable = remember(ownReactions) { ownReactions.toImmutableList() }
    val heartHover = remember { MutableInteractionSource() }
    val heartHovered by heartHover.collectIsHoveredAsState()
    val pickerHover = remember { MutableInteractionSource() }
    val pickerHovered by pickerHover.collectIsHoveredAsState()
    val hovered = heartHovered || pickerHovered
    // Only a hover-opened picker closes on hover exit; a right-click or long-press one waits for a pick.
    var openedByHover by remember { mutableStateOf(false) }
    // Set by a click or Esc; only leaving the heart re-arms hover, or a resting pointer would reopen it.
    var hoverSuppressed by remember { mutableStateOf(false) }
    val input = LocalCommentsInput.current
    val dismissByUser = {
        quickMenu = false
        hoverSuppressed = heartHovered || pickerHovered
    }
    LaunchedEffect(hovered, canReact) {
        if (!hovered) hoverSuppressed = false
        if (!canReact) return@LaunchedEffect
        if (hovered && !quickMenu) {
            delay(HoverOpenDelay)
            if (hoverSuppressed || quickMenu) return@LaunchedEffect
            openedByHover = true
            quickMenu = true
        } else if (!hovered && openedByHover && quickMenu) {
            delay(HoverCloseDelay)
            quickMenu = false
        }
    }
    val openPicker = {
        openedByHover = false
        quickMenu = true
    }
    if (input != null && quickMenu && openedByHover) {
        DisposableEffect(input) {
            val close: () -> Unit = { dismissByUser() }
            input.escape = close
            // Esc reaches the host only through focus; a composer that already has it keeps it.
            if (!input.hasFocus) input.sink.requestFocus()
            onDispose { if (input.escape === close) input.escape = null }
        }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.widthIn(min = 48.dp),
    ) {
        Box {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { toggleableState = ToggleableState(liked) }
                    .then(if (canReact) Modifier.onSecondaryPress(openPicker) else Modifier)
                    .combinedClickable(
                        enabled = canReact,
                        role = Role.Checkbox,
                        interactionSource = heartHover,
                        indication = ripple(bounded = false, radius = 20.dp),
                        onLongClickLabel = stringResource(MR.string.feed_post_react),
                        onLongClick = openPicker,
                        onClick = {
                            dismissByUser()
                            onToggleReaction(FeedHeart)
                            scope.launch {
                                scale.animateTo(1.3f, bounce)
                                scale.animateTo(1f, bounce)
                            }
                        },
                    ),
            ) {
                Icon(
                    imageVector = if (liked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    contentDescription = stringResource(MR.string.feed_comment_like),
                    tint = if (liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp).scale(scale.value),
                )
            }
            ReactionMenuPopup(
                expanded = quickMenu,
                onDismissRequest = { quickMenu = false },
                // A focusable popup grabs the pointer, so hovering off it could never close it.
                focusable = !openedByHover,
                modifier = Modifier.hoverable(pickerHover),
                userDefaultReactions = FeedQuickReactions,
                ownReactions = ownImmutable,
                onSelect = { emoji ->
                    quickMenu = false
                    onToggleReaction(emoji)
                },
                onShowAllEmojis = {
                    quickMenu = false
                    fullPicker = true
                },
            )
        }
        if (tallies.hearts > 0) {
            Text(
                text = tallies.hearts.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.offset(y = (-8).dp),
            )
        }
        if (tallies.otherTotal > 0) {
            Text(
                text = stringResource(MR.string.feed_comment_other_reactions, tallies.otherGlyphs, tallies.otherTotal),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (fullPicker) {
        EmojiSelectorDialog(
            onDismiss = { fullPicker = false },
            onEmojiSelected = { emoji ->
                fullPicker = false
                onToggleReaction(emoji)
            },
        )
    }
}

private val HoverOpenDelay = 400.milliseconds
private val HoverCloseDelay = 250.milliseconds

@Composable
private fun CommentMedia(comment: PostCommentItem) {
    val mediaKey = comment.mediaPayloadKey ?: return
    val mediaPayloads = comment.payloads.filter { it.key == mediaKey }.ifEmpty { return }

    MomentMediaGallery(
        payloads = mediaPayloads,
        fileId = comment.fileId,
        driveId = comment.driveId,
        peer = comment.driveOwnerOdinId?.let { odinId ->
            comment.globalTransitId?.let { gtid -> PeerFileRef(odinId, gtid, FEED_APP.slug) }
        },
        previewThumbnail = comment.previewThumbnail,
        keyHeader = comment.keyHeader,
        isEncrypted = comment.isEncrypted,
        modifier = Modifier
            .padding(top = 4.dp)
            .clip(MaterialTheme.shapes.medium),
        sharedTransitionScope = null,
        animatedVisibilityScope = null,
        messageId = comment.id,
        downloadingFiles = emptySet(),
    )
}
