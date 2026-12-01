package id.homebase.core.ui.screens.feed

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.CommentPreview
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.chat.data.ContactUiModel
import id.homebase.core.feed.services.EmbeddedPost
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import id.homebase.core.widget.EmojiReaction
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
            post(sender = null, embeddedAuthor = "nameless.page", commenters = listOf("samwise.gamgee.demo.rocks", "bad commenter")),
        )

        names.resolveAuthorsOf(posts)
        names.resolveAuthorsOf(posts)
        advanceUntilIdle()

        assertEquals(4, calls.size)
        assertEquals(
            mapOf(
                OdinId("frodo.baggins.demo.rocks") to "Name of frodo.baggins.demo.rocks",
                OdinId("michael.seifert.page") to "Name of michael.seifert.page",
                OdinId("samwise.gamgee.demo.rocks") to "Name of samwise.gamgee.demo.rocks",
            ),
            names.names.value,
        )
    }

    @Test
    fun resolvesEachReactorOnce() = runTest {
        val calls = mutableListOf<OdinId>()
        val names = FeedAuthorNames(this) { id -> calls += id; "Name of ${id.domainName}" }
        val stranger = OdinId("gustaf.lansner.id.pub")
        val reactors = listOf("❤️", "😂").map { EmojiReaction(Uuid.random(), it, stranger, UnixTimeUtc(0)) }

        names.resolveReactors(reactors)
        names.resolveReactors(reactors)
        advanceUntilIdle()

        assertEquals(listOf(stranger), calls)
        assertEquals(mapOf(stranger to "Name of gustaf.lansner.id.pub"), names.names.value)
    }

    @Test
    fun domainNamedContactDoesNotHideResolvedName() {
        val unsaved = ContactUiModel.fallbackFor(OdinId("michael.seifert.page"))
        val saved = ContactUiModel.fallbackFor(OdinId("sam.gamgee.demo.rocks")).copy(name = "Sam")
        val merged = FeedAuthorNames.withContactNames(
            mapOf(OdinId("michael.seifert.page") to "Michael Seifert"),
            listOf(unsaved, saved),
        )
        assertEquals("Michael Seifert", merged[OdinId("michael.seifert.page")])
        assertEquals("Sam", merged[OdinId("sam.gamgee.demo.rocks")])
    }

    private fun post(sender: String?, embeddedAuthor: String?, commenters: List<String> = emptyList()) = FeedPostItem(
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
        reactionPreview = ReactionSummary(
            comments = commenters.map {
                CommentPreview(created = 0, updated = 0, fileId = "f", isEncrypted = false, odinId = it, content = "")
            },
        ),
        senderOdinId = sender?.let { OdinId(it) },
        originalAuthor = null,
        versionTag = null,
        ownReactions = emptyList(),
        commentCount = 0,
        isEncrypted = false,
        acl = null,
    )
}
