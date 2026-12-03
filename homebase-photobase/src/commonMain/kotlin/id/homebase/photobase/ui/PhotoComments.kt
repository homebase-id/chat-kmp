package id.homebase.photobase.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.util.truncateToCodePoints
import id.homebase.core.util.formatMomentDate
import id.homebase.core.widget.AddReactionChip
import id.homebase.core.widget.EmojiSelection
import id.homebase.core.widget.ReactionList
import id.homebase.core.widget.ReactionMenu
import id.homebase.photobase.social.MAX_COMMENT_CODE_POINTS
import id.homebase.photobase.social.PhotoComment
import id.homebase.photobase.social.PhotoReactions
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.delete
import id.homebase.resources.edit
import id.homebase.resources.photobase_comments_byline
import id.homebase.resources.photobase_comments_deleting
import id.homebase.resources.photobase_comments_earlier
import id.homebase.resources.photobase_comments_editing
import id.homebase.resources.photobase_comments_empty
import id.homebase.resources.photobase_comments_fewer
import id.homebase.resources.photobase_comments_hint
import id.homebase.resources.photobase_comments_more
import id.homebase.resources.photobase_comments_title
import id.homebase.resources.save
import id.homebase.resources.send
import id.homebase.resources.you
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * The photo's reactions and comments: a section of its Info sheet. It starts on the newest few and shows more of the
 * earlier ones a few at a time, so a long thread doesn't bury the photo's details.
 */
@Composable
internal fun PhotoComments(
    photoId: Uuid,
    comments: Flow<List<PhotoComment>>,
    photoReactions: Flow<PhotoReactions>,
    commentReactionsOf: (PhotoComment) -> Flow<PhotoReactions>,
    draft: PhotoCommentDraft,
    deleting: Set<Uuid>,
    onAction: (PhotoGalleryUiAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shown by comments.collectAsStateWithLifecycle(null)
    // The photo or comment whose emoji menu is open, by id, and the reaction it sends.
    var reactingOn by remember { mutableStateOf<Uuid?>(null) }
    var reactingTo by remember { mutableStateOf<((String) -> PhotoGalleryUiAction)?>(null) }
    var pickingAll by remember { mutableStateOf(false) }
    var showing by remember(photoId) { mutableIntStateOf(FIRST_SHOWN) }
    val startReacting = { on: Uuid, reaction: (String) -> PhotoGalleryUiAction ->
        reactingOn = on
        reactingTo = reaction
        pickingAll = false
    }
    val react = { reaction: (String) -> PhotoGalleryUiAction, emoji: String ->
        onAction(reaction(emoji))
        reactingOn = null
        reactingTo = null
        pickingAll = false
    }
    // Under what it reacts to, so it opens where the tap was, wherever the sheet is scrolled.
    val picker: @Composable (Uuid) -> Unit = { on ->
        reactingTo?.takeIf { reactingOn == on }?.let { target ->
            if (pickingAll) {
                Box(Modifier.heightIn(max = 320.dp)) { EmojiSelection(onEmojiSelected = { react(target, it) }) }
            } else {
                ReactionMenu(onSelect = { react(target, it) }, onShowAllEmojis = { pickingAll = true }, modifier = Modifier.padding(8.dp))
            }
        }
    }
    Column(modifier.fillMaxWidth()) {
        Reactions(
            photoReactions,
            onReact = { startReacting(photoId) { emoji -> PhotoGalleryUiAction.ToggleReaction(photoId, emoji) } },
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        picker(photoId)
        val list = shown
        when {
            list == null -> Unit
            list.isEmpty() -> Text(
                stringResource(MR.string.photobase_comments_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            else -> {
                Text(
                    stringResource(MR.string.photobase_comments_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp),
                )
                // The earlier ones come in above, where they belong in the thread.
                val earlier = (list.size - showing).coerceAtMost(SHOWN_MORE)
                val expanded = showing > FIRST_SHOWN && list.size > FIRST_SHOWN
                if (earlier > 0 || expanded) {
                    Row(Modifier.padding(horizontal = 12.dp)) {
                        if (earlier > 0) {
                            TextButton(onClick = { showing += SHOWN_MORE }) {
                                Text(pluralStringResource(MR.plurals.photobase_comments_earlier, earlier, earlier))
                            }
                        }
                        if (expanded) {
                            TextButton(onClick = { showing = FIRST_SHOWN }) { Text(stringResource(MR.string.photobase_comments_fewer)) }
                        }
                    }
                }
                list.takeLast(showing).forEach { comment ->
                    key(comment.id) {
                        CommentRow(
                            comment,
                            remember(comment) { commentReactionsOf(comment) },
                            deleting = comment.id in deleting,
                            // A comment takes reactions once the server has it.
                            onReact = { startReacting(comment.id) { emoji -> PhotoGalleryUiAction.ToggleCommentReaction(comment, emoji) } }
                                .takeIf { comment.fileId != null && comment.id !in deleting },
                            onEdit = { draft.edit(comment) }.takeIf { comment.senderOdinId == null && comment.versionTag != null },
                            onDelete = {
                                if (draft.editing?.id == comment.id) draft.clear()
                                onAction(PhotoGalleryUiAction.DeleteComment(comment.id))
                            }.takeIf { comment.senderOdinId == null },
                        )
                        picker(comment.id)
                    }
                }
            }
        }
    }
}

// Shared with the thread, whose menu starts an edit, because the field is pinned apart from it.
@Stable
internal class PhotoCommentDraft {
    var text by mutableStateOf("")
    var editing by mutableStateOf<PhotoComment?>(null)
        private set

    fun edit(comment: PhotoComment) {
        editing = comment
        text = comment.body
    }

    fun clear() {
        editing = null
        text = ""
    }
}

private const val FIRST_SHOWN = 3
private const val SHOWN_MORE = 5

@Composable
private fun Reactions(of: Flow<PhotoReactions>, onReact: (() -> Unit)?, modifier: Modifier = Modifier) {
    val reactions by of.collectAsStateWithLifecycle(PhotoReactions())
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        reactions.summary?.let { summary ->
            ReactionList(reactionSummary = summary, onReactionClick = { onReact?.invoke() }, ownReactions = reactions.own)
        }
        if (onReact != null) AddReactionChip(onClick = onReact)
    }
}

@Composable
private fun CommentRow(
    comment: PhotoComment,
    reactions: Flow<PhotoReactions>,
    deleting: Boolean,
    onReact: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val who = comment.senderOdinId?.domainName ?: stringResource(MR.string.you)
            val byline = stringResource(MR.string.photobase_comments_byline, who, formatMomentDate(Instant.fromEpochMilliseconds(comment.userDateMs)))
            Text(byline, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(comment.body, style = MaterialTheme.typography.bodyMedium)
            Reactions(reactions, onReact)
        }
        if (deleting) {
            val busy = stringResource(MR.string.photobase_comments_deleting)
            Box(Modifier.size(48.dp).semantics { contentDescription = busy }, contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
            }
        } else if (onEdit != null || onDelete != null) {
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(MR.string.photobase_comments_more))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    onEdit?.let { edit -> DropdownMenuItem(text = { Text(stringResource(MR.string.edit)) }, onClick = { menu = false; edit() }) }
                    onDelete?.let { delete -> DropdownMenuItem(text = { Text(stringResource(MR.string.delete)) }, onClick = { menu = false; delete() }) }
                }
            }
        }
    }
}

@Composable
internal fun PhotoCommentField(photoId: Uuid, draft: PhotoCommentDraft, onAction: (PhotoGalleryUiAction) -> Unit, expandSheet: suspend () -> Unit) {
    val editing = draft.editing != null
    val focus = remember { FocusRequester() }
    // The field is below the fold of a half-open sheet: an edit started from the thread brings it up and into it.
    // Only when one starts: a docked panel paging back to a photo mid-edit leaves the arrow keys with the photo.
    LaunchedEffect(draft) {
        snapshotFlow { draft.editing }.drop(1).filterNotNull().collect {
            focus.requestFocus()
            expandSheet()
        }
    }
    val send = {
        val body = draft.text.trim()
        if (body.isNotEmpty()) {
            val edited = draft.editing
            val tag = edited?.versionTag
            onAction(if (edited != null && tag != null) PhotoGalleryUiAction.EditComment(edited.id, tag, body) else PhotoGalleryUiAction.PostComment(photoId, body))
            draft.clear()
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (editing) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(MR.string.photobase_comments_editing),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = draft::clear) { Icon(Icons.Default.Close, contentDescription = stringResource(MR.string.cancel)) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = draft.text,
                onValueChange = { draft.text = it.truncateToCodePoints(MAX_COMMENT_CODE_POINTS) },
                placeholder = { Text(stringResource(MR.string.photobase_comments_hint)) },
                maxLines = 4,
                modifier = Modifier.weight(1f).focusRequester(focus),
            )
            IconButton(onClick = send, enabled = draft.text.isNotBlank()) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = stringResource(if (editing) MR.string.save else MR.string.send),
                )
            }
        }
    }
}
