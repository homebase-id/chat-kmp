package id.homebase.core.ui.screens.feed.widget

import id.homebase.core.feed.services.CanReact
import id.homebase.core.feed.services.DenyReason
import id.homebase.resources.MR
import id.homebase.resources.feed_comment_denied_anonymous
import id.homebase.resources.feed_comment_read_only
import id.homebase.resources.feed_comment_denied_no_access
import id.homebase.resources.feed_comment_denied_unknown
import id.homebase.resources.feed_needs_set_up_to_comment
import id.homebase.resources.feed_post_detail_comments_disabled
import org.jetbrains.compose.resources.StringResource

// Null while the verdict is still resolving — no message beats a message that flips a moment later.
internal fun commentDenial(
    hasPost: Boolean,
    postAllowsComment: Boolean,
    canReact: CanReact?,
    readFromAuthor: Boolean = false,
    needsSetUp: Boolean = false,
): StringResource? = when {
    !hasPost -> null
    !postAllowsComment -> MR.string.feed_post_detail_comments_disabled
    needsSetUp -> MR.string.feed_needs_set_up_to_comment
    canReact == null || canReact.allowsComment -> if (readFromAuthor) MR.string.feed_comment_read_only else null
    canReact !is CanReact.Denied -> MR.string.feed_post_detail_comments_disabled
    else -> when (canReact.reason) {
        DenyReason.NotAuthenticated -> MR.string.feed_comment_denied_anonymous
        DenyReason.NotAuthorized -> MR.string.feed_comment_denied_no_access
        DenyReason.DisabledOnPost -> MR.string.feed_post_detail_comments_disabled
        DenyReason.Unknown -> MR.string.feed_comment_denied_unknown
    }
}
