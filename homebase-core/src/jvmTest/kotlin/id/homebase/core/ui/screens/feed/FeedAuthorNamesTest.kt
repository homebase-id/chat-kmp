package id.homebase.core.ui.screens.feed

import id.homebase.api.client.KeyHeader
import id.homebase.api.common.OdinId
import id.homebase.core.feed.services.EmbeddedPost
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

class FeedAuthorNamesTest {

    @Test
    fun resolvesPostAndEmbeddedAuthorsOnceAndSkipsInvalidAndNameless() = runTest {
        val calls = mutableListOf<OdinId>()
        val names = FeedAuthorNames(this) { id ->
            calls += id
            if (id.domainName == "nameless.page") null else "Name of ${id.domainName}"
        }
        val posts = listOf(
            post(sender = "frodo.baggins.demo.rocks", embeddedAuthor = "michael.seifert.page"),
            post(sender = "frodo.baggins.demo.rocks", embeddedAuthor = "michael.seifert.page"),
            post(sender = "frodo.baggins.demo.rocks", embeddedAuthor = "not a domain"),
            post(sender = null, embeddedAuthor = "nameless.page"),
        )

        names.resolveAuthorsOf(posts)
        names.resolveAuthorsOf(posts)
        advanceUntilIdle()

        assertEquals(3, calls.size)
        assertEquals(
            mapOf(
                OdinId("frodo.baggins.demo.rocks") to "Name of frodo.baggins.demo.rocks",
                OdinId("michael.seifert.page") to "Name of michael.seifert.page",
            ),
            names.names.value,
        )
    }

    private fun post(sender: String?, embeddedAuthor: String?) = FeedPostItem(
        id = Uuid.random(),
        fileId = Uuid.random(),
        globalTransitId = null,
        driveId = Uuid.random(),
        keyHeader = KeyHeader.empty(),
        payloads = emptyList(),
        caption = "",
        type = PostType.Tweet,
        channelId = Uuid.random().toString(),
        slug = "post",
        reactAccess = ReactAccess.All,
        embeddedPost = EmbeddedPost(authorOdinId = embeddedAuthor),
        userDateMs = 0,
        createdMs = 0,
        previewThumbnail = null,
        reactionPreview = null,
        senderOdinId = sender?.let { OdinId(it) },
        originalAuthor = null,
        versionTag = null,
        ownReactions = emptyList(),
        commentCount = 0,
        isEncrypted = false,
        acl = null,
    )
}
