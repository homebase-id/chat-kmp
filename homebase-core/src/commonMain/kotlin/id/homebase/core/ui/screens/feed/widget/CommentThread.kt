package id.homebase.core.ui.screens.feed.widget

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.homebase.api.common.OdinId
import id.homebase.core.feed.services.CanReact
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.core.feed.services.threadRootId
import id.homebase.resources.MR
import id.homebase.resources.feed_comment_hide_replies
import id.homebase.resources.feed_comment_view_replies
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

// Hoisted to the list's host: lazy rows leave composition when scrolled away, and would forget both.
@Stable
class CommentThreadState {
    var editingId by mutableStateOf<Uuid?>(null)
    val expanded = mutableStateSetOf<Uuid>()
}

@Composable
fun rememberCommentThreadState(): CommentThreadState = remember { CommentThreadState() }

// A reply whose parent isn't loaded renders as a top-level row rather than vanishing.
internal fun threadOf(comments: List<PostCommentItem>): List<Pair<PostCommentItem, List<PostCommentItem>>> {
    val topLevelIds = comments.filter { it.replyToId == null }.mapTo(HashSet()) { it.id }
    val replies = comments.filter { it.replyToId in topLevelIds }.groupBy { it.replyToId }
    return comments
        .filter { it.replyToId == null || it.replyToId !in topLevelIds }
        .map { it to replies[it.id].orEmpty() }
}

// [canReply] is the composer's own gate, so Reply never opens a reply with nowhere to write it.
fun LazyListScope.commentThreadItems(
    thread: List<Pair<PostCommentItem, List<PostCommentItem>>>,
    state: CommentThreadState,
    displayNameFor: (OdinId?) -> String,
    isMine: (PostCommentItem) -> Boolean,
    onToggleCommentReaction: (PostCommentItem, String) -> Unit,
    onReply: (PostCommentItem) -> Unit,
    onEdit: (PostCommentItem, String) -> Unit,
    onDelete: (PostCommentItem) -> Unit,
    onBlockAuthor: (OdinId) -> Unit,
    canReply: Boolean,
    permission: CanReact?,
    canEditOwn: Boolean = true,
    // Added to the rows' own start and end padding.
    inset: Dp = 0.dp,
) {
    val row: @Composable LazyItemScope.(PostCommentItem, Boolean) -> Unit = { comment, isReply ->
        val mine = isMine(comment)
        val author = comment.originalAuthor ?: comment.senderOdinId
        CommentRow(
            comment = comment,
            displayName = displayNameFor(author),
            isReply = isReply,
            isMine = mine && canEditOwn,
            // An orphan's root isn't loaded, so an answer to it couldn't be filed under that root.
            canReply = canReply && (isReply || comment.replyToId == null),
            canReact = permission?.allowsEmoji ?: true,
            isEditing = state.editingId == comment.id,
            onToggleReaction = { emoji -> onToggleCommentReaction(comment, emoji) },
            onReply = {
                state.expanded += comment.threadRootId
                onReply(comment)
            },
            onStartEdit = { state.editingId = comment.id },
            onSaveEdit = { newBody ->
                state.editingId = null
                onEdit(comment, newBody)
            },
            onCancelEdit = { state.editingId = null },
            onDelete = { onDelete(comment) },
            onBlock = if (mine || author == null) null else ({ onBlockAuthor(author) }),
            modifier = Modifier.animateItem().padding(horizontal = inset),
        )
    }

    // String keys: a Uuid isn't Bundle-saveable, which LazyColumn requires of keys on Android.
    thread.forEach { (comment, replies) ->
        item(key = comment.id.toString()) { row(comment, false) }
        if (replies.isEmpty()) return@forEach
        val expanded = comment.id in state.expanded
        item(key = "replies-${comment.id}") {
            RepliesToggle(
                count = replies.size,
                expanded = expanded,
                onClick = { if (expanded) state.expanded -= comment.id else state.expanded += comment.id },
                modifier = Modifier.animateItem().padding(horizontal = inset),
            )
        }
        if (expanded) items(replies, key = { it.id.toString() }) { reply -> row(reply, true) }
    }
}

@Composable
private fun RepliesToggle(
    count: Int,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 60.dp),
    ) {
        HorizontalDivider(
            modifier = Modifier.width(24.dp),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp),
        ) {
            Text(
                text = if (expanded) {
                    stringResource(MR.string.feed_comment_hide_replies)
                } else {
                    pluralStringResource(MR.plurals.feed_comment_view_replies, count, count)
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
