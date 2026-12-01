package id.homebase.core.ui.screens.feed.widget

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Comment
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.homebase.core.feed.services.CanReact
import id.homebase.core.feed.services.DenyReason
import id.homebase.resources.MR
import id.homebase.resources.feed_comment_denied_anonymous
import id.homebase.resources.feed_comment_denied_no_access
import id.homebase.resources.feed_comment_denied_unknown
import id.homebase.resources.feed_comments_empty_body
import id.homebase.resources.feed_comments_empty_title
import id.homebase.resources.feed_post_detail_comments_disabled
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

// Null while the verdict is still resolving — no message beats a message that flips a moment later.
internal fun commentDenial(
    hasPost: Boolean,
    postAllowsComment: Boolean,
    canReact: CanReact?,
): StringResource? = when {
    !hasPost -> null
    !postAllowsComment -> MR.string.feed_post_detail_comments_disabled
    canReact == null || canReact.allowsComment -> null
    canReact !is CanReact.Denied -> MR.string.feed_post_detail_comments_disabled
    else -> when (canReact.reason) {
        DenyReason.NotAuthenticated -> MR.string.feed_comment_denied_anonymous
        DenyReason.NotAuthorized -> MR.string.feed_comment_denied_no_access
        DenyReason.DisabledOnPost -> MR.string.feed_post_detail_comments_disabled
        DenyReason.Unknown -> MR.string.feed_comment_denied_unknown
    }
}

@Composable
internal fun CommentsEmptyState(denial: StringResource?, modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 24.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(72.dp)
                .background(MaterialTheme.colorScheme.secondaryContainer, MaterialShapes.Cookie9Sided.toShape()),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Comment,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(32.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(MR.string.feed_comments_empty_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(denial ?: MR.string.feed_comments_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
