package id.homebase.core.ui.screens.feed.widget

import id.homebase.core.feed.services.CanReact
import id.homebase.resources.MR
import id.homebase.resources.feed_needs_set_up_to_comment
import id.homebase.resources.feed_post_detail_comments_disabled
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CommentDenialTest {
    @Test
    fun beforeFeedsSetUpTheComposerSaysSoUnlessThePostTakesNoComments() {
        assertEquals(MR.string.feed_needs_set_up_to_comment, commentDenial(true, true, CanReact.All, needsSetUp = true))
        assertEquals(MR.string.feed_needs_set_up_to_comment, commentDenial(true, true, null, needsSetUp = true))
        assertEquals(MR.string.feed_post_detail_comments_disabled, commentDenial(true, false, CanReact.All, needsSetUp = true))
        assertNull(commentDenial(true, true, CanReact.All, needsSetUp = false))
    }
}
