package id.homebase.photobase.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.photobase.social.PhotoReactions
import id.homebase.resources.MR
import id.homebase.resources.photobase_comments_title
import kotlinx.coroutines.flow.Flow
import org.jetbrains.compose.resources.stringResource

/** The photo's comment button and count, for the viewer's bottom band. */
@Composable
internal fun PhotoCommentsButton(reactions: Flow<PhotoReactions>, onClick: () -> Unit) {
    val shown by reactions.collectAsStateWithLifecycle(PhotoReactions())
    val count = shown.summary?.totalCommentCount ?: 0
    val countLabel = remember(count) { count.toString() }
    IconButton(onClick = onClick) {
        Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = stringResource(MR.string.photobase_comments_title))
    }
    if (count > 0) Text(text = countLabel, style = MaterialTheme.typography.labelLarge)
}
