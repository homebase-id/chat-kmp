package id.homebase.core.ui.screens.feed.widget

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import id.homebase.api.common.OdinId
import id.homebase.core.feed.services.CanReact
import id.homebase.core.feed.services.PostCommentItem
import kotlin.uuid.Uuid

private fun PostCommentItem.blockAction(
    isMine: Boolean,
    onBlockAuthor: (OdinId) -> Unit,
): (() -> Unit)? {
    if (isMine) return null
    val author = originalAuthor ?: senderOdinId ?: return null
    return { onBlockAuthor(author) }
}

// [permission] is one verdict for the whole post; null (unresolved) leaves the heart visible. [canReply] is the
// same gate the composer uses, so Reply never opens a reply with nowhere to write it.
@Composable
fun CommentThread(
    comments: List<PostCommentItem>,
    displayNameFor: (OdinId?) -> String,
    isMine: (PostCommentItem) -> Boolean,
    onToggleCommentReaction: (PostCommentItem, String) -> Unit,
    onReply: (PostCommentItem) -> Unit,
    onEdit: (PostCommentItem, String) -> Unit,
    onDelete: (PostCommentItem) -> Unit,
    onBlockAuthor: (OdinId) -> Unit,
    modifier: Modifier = Modifier,
    canReply: Boolean,
    permission: CanReact? = null,
) {
    val topLevel = comments.filter { it.replyToId == null }
    val repliesByParent: Map<Uuid, List<PostCommentItem>> =
        comments.filter { it.replyToId != null }.groupBy { it.replyToId!! }

    // Owned here so the draft and Save/Cancel stay local UI state — the VM only hears the final body.
    var editingId by remember { mutableStateOf<Uuid?>(null) }

    @Composable
    fun ThreadRow(comment: PostCommentItem, isReply: Boolean) {
        // Keyed by comment id, not position: the thread is live, and the row's remembered menu state would
        // otherwise re-bind to whichever comment slid into the slot.
        key(comment.id) {
            val mine = isMine(comment)
            CommentRow(
                comment = comment,
                displayName = displayNameFor(comment.originalAuthor ?: comment.senderOdinId),
                isReply = isReply,
                isMine = mine,
                canReply = !isReply && canReply,
                canReact = permission?.allowsEmoji ?: true,
                isEditing = editingId == comment.id,
                onToggleReaction = { emoji -> onToggleCommentReaction(comment, emoji) },
                onReply = { onReply(comment) },
                onStartEdit = { editingId = comment.id },
                onSaveEdit = { newBody ->
                    editingId = null
                    onEdit(comment, newBody)
                },
                onCancelEdit = { editingId = null },
                onDelete = { onDelete(comment) },
                onBlock = comment.blockAction(mine, onBlockAuthor),
            )
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        topLevel.forEach { comment ->
            ThreadRow(comment, isReply = false)
            repliesByParent[comment.id].orEmpty().forEach { reply -> ThreadRow(reply, isReply = true) }
        }
    }
}
