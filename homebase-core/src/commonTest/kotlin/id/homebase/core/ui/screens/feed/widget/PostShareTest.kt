package id.homebase.core.ui.screens.feed.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.client.KeyHeader
import id.homebase.api.common.OdinId
import id.homebase.core.feed.services.EmbeddedPost
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import id.homebase.core.feed.services.shareAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class PostShareTest {
    private val shared = mutableListOf<String>()

    private fun post(isEncrypted: Boolean, author: String? = "frodo.baggins.demo.rocks") = FeedPostItem(
        id = Uuid.random(),
        fileId = Uuid.random(),
        globalTransitId = null,
        driveId = Uuid.random(),
        keyHeader = KeyHeader.empty(),
        payloads = emptyList(),
        caption = "",
        type = PostType.Tweet,
        channelId = "chan-1",
        slug = "the-slug",
        reactAccess = ReactAccess.All,
        embeddedPost = EmbeddedPost(),
        userDateMs = 0,
        createdMs = 0,
        previewThumbnail = null,
        reactionPreview = null,
        senderOdinId = null,
        originalAuthor = author?.let { OdinId(it) },
        versionTag = null,
        ownReactions = emptyList(),
        commentCount = 0,
        isEncrypted = isEncrypted,
        acl = null,
    )

    @Test
    fun aPublicPostHandsItsPermalinkToTheShareSink() {
        val action = assertNotNull(post(isEncrypted = false).shareAction { shared += it })
        action()
        assertEquals(listOf("https://frodo.baggins.demo.rocks/posts/chan-1/the-slug"), shared)
    }

    @Test
    fun anEncryptedPostHasNoShareAction() {
        assertNull(post(isEncrypted = true).shareAction { shared += it })
    }

    @Test
    fun aPostWithNoKnownAuthorHasNoShareAction() {
        assertNull(post(isEncrypted = false, author = null).shareAction { shared += it })
    }

    @Test
    fun theShareButtonShowsOnlyWhenThereIsAnAction() = runComposeUiTest {
        val action = post(isEncrypted = false).shareAction { shared += it }
        setContent {
            MaterialTheme {
                PostInteracts(
                    reactionSummary = null,
                    ownReactions = emptyList(),
                    commentCount = 0,
                    reactAccess = ReactAccess.All,
                    onToggleReaction = {},
                    onOpenComments = {},
                    onShowReactors = {},
                    onShare = action,
                )
            }
        }
        onNodeWithContentDescription("Share").performClick()
        assertEquals(listOf("https://frodo.baggins.demo.rocks/posts/chan-1/the-slug"), shared)
    }

    @Test
    fun noShareButtonWithoutAnAction() = runComposeUiTest {
        setContent {
            MaterialTheme {
                PostInteracts(
                    reactionSummary = null,
                    ownReactions = emptyList(),
                    commentCount = 0,
                    reactAccess = ReactAccess.All,
                    onToggleReaction = {},
                    onOpenComments = {},
                    onShowReactors = {},
                    onShare = post(isEncrypted = true).shareAction { shared += it },
                )
            }
        }
        onNodeWithContentDescription("Share").assertDoesNotExist()
    }
}
