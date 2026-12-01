package id.homebase.core.feed

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.files.DataSource
import id.homebase.api.client.drives.files.reactions.DriveFileGroupReactionProvider
import id.homebase.api.client.drives.files.reactions.PeerReactionTarget
import id.homebase.api.client.drives.files.reactions.ReactionContent
import id.homebase.api.client.drives.files.reactions.SetReactionsOutboxRequest
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.Outbox
import id.homebase.core.config.feedLabeledDrive
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.core.feed.services.PostReactionService
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

// A followed post is a copy on our feed drive; its reactions belong on the author's original.
class PostReactionFeedReferenceToggleTest {

    private val feedDrive = feedLabeledDrive.drive.alias

    private lateinit var env: FeedTestEnv

    private fun runFeedTest(body: suspend TestScope.() -> Unit) = runTest {
        env = FeedTestEnv(this)
        env.login()
        advanceUntilIdle()
        try {
            body()
        } finally {
            env.close()
        }
    }

    @AfterTest
    fun teardown() {
        if (::env.isInitialized) runCatching { env.close() }
    }

    private val requested = mutableListOf<String>()

    private fun service(body: String = "") = PostReactionService(
        reactionProvider = DriveFileGroupReactionProvider(
            HttpClient(MockEngine { requested += it.url.encodedPath; respond(body, HttpStatusCode.OK) }),
            env.credentialsManager,
        ),
        optimisticWriter = env.optimisticWriter,
        outboxSync = env.outboxSync,
        credentialsManager = env.credentialsManager,
    )

    // A group-reaction recipient looks the post up on OUR drive alias, its own feed drive, where the post isn't.
    @Test
    fun toggleReaction_isSentToTheAuthorsChannelDrive_notAsAGroupReactionRecipient() = runFeedTest {
        val post = feedReferencePost()

        service().toggleReaction(post, "❤️", reacted = true)
        advanceUntilIdle()

        val request = drainAllRows().single().decodeSetReactions()
        assertEquals(
            PeerReactionTarget(OdinId("frodo.example.com"), FeedProtocol.PublicChannelDriveAlias, post.globalTransitId!!),
            request.peer,
        )
        assertEquals(emptyList(), request.recipients)
        assertEquals(post.fileId, request.fileId)
        assertEquals(listOf(OdinSystemSerializer.serialize(ReactionContent("❤️"))), request.add)
        assertEquals(emptyList(), request.remove)
    }

    @Test
    fun toggleReaction_removesTheReaction_whenTheCallerNowShowsItOff() = runFeedTest {
        service().toggleReaction(feedReferencePost(), "❤️", reacted = false)
        advanceUntilIdle()

        val request = drainAllRows().single().decodeSetReactions()
        assertEquals(emptyList(), request.add)
        assertEquals(listOf(OdinSystemSerializer.serialize(ReactionContent("❤️"))), request.remove)
    }

    // The server strips senderOdinId on a follower's copy, so the author can only come from originalAuthor.
    @Test
    fun toggleReaction_findsTheAuthor_whenTheServerStrippedTheSenderOnOurCopy() = runFeedTest {
        val post = feedReferencePost().copy(senderOdinId = null)

        service().toggleReaction(post, "❤️", reacted = true)
        advanceUntilIdle()

        assertEquals(post.originalAuthor, drainAllRows().single().decodeSetReactions().peer?.odinId)
    }

    // On a collaborative channel the writer isn't the host; the copy's dataSource names the host.
    @Test
    fun toggleReaction_goesToTheHostTheCopyCameFrom() = runFeedTest {
        val hostDrive = Uuid.random()
        val post = feedReferencePost().copy(dataSource = DataSource("sam.example.com", hostDrive, payloadsAreRemote = true))

        service().toggleReaction(post, "❤️", reacted = true)
        advanceUntilIdle()

        assertEquals(
            PeerReactionTarget(OdinId("sam.example.com"), hostDrive, post.globalTransitId!!),
            drainAllRows().single().decodeSetReactions().peer,
        )
    }

    // Our feed copy never takes the reaction, so our own is read back from the original.
    @Test
    fun ownReactions_onAFollowedPost_areReadFromTheOriginal() = runFeedTest {
        val post = feedReferencePost()
        val held = """["{\"emoji\":\"❤️\"}"]"""

        assertEquals(listOf("❤️"), service(body = held).ownReactions(post))
        assertEquals(
            listOf("/api/v2/peer/frodo.example.com/drives/${FeedProtocol.PublicChannelDriveAlias}/files/by-gtid/${post.globalTransitId}/reactions/listbyidentity"),
            requested,
        )
    }

    @Test
    fun listReactors_onAFollowedPost_readsTheOriginalsRoster() = runFeedTest {
        val post = feedReferencePost()
        val roster = """{"reactions":[{"odinId":"sam.example.com","reactionContent":"{\"emoji\":\"❤️\"}","created":1}]}"""

        val reactors = service(body = roster).listReactors(post)

        assertEquals(listOf(OdinId("sam.example.com") to "❤️"), reactors.map { it.odinId to it.emoji })
        assertEquals(
            listOf("/api/v2/peer/frodo.example.com/drives/${FeedProtocol.PublicChannelDriveAlias}/files/by-gtid/${post.globalTransitId}/reactions/list"),
            requested,
        )
    }

    @Test
    fun toggleReaction_onACommentOfAFollowedPost_isSentToTheAuthorsOriginal() = runFeedTest {
        val post = feedReferencePost()
        val comment = peerComment(post)

        service().toggleReaction(post, comment, "❤️", reacted = true)
        advanceUntilIdle()

        val request = drainAllRows().single().decodeSetReactions()
        assertEquals(
            PeerReactionTarget(OdinId("frodo.example.com"), FeedProtocol.PublicChannelDriveAlias, comment.globalTransitId!!),
            request.peer,
        )
        assertEquals(listOf(OdinSystemSerializer.serialize(ReactionContent("❤️"))), request.add)
    }

    // A collaborative channel's comments are read from the channel owner, not the post's writer.
    @Test
    fun toggleReaction_onACommentReadOverPeer_goesWhereTheCommentWasRead() = runFeedTest {
        val post = feedReferencePost().copy(originalAuthor = OdinId("sam.example.com"))
        val commentDrive = Uuid.random()
        val comment = peerComment(post).copy(driveId = commentDrive)

        service().toggleReaction(post, comment, "❤️", reacted = true)
        advanceUntilIdle()

        assertEquals(
            PeerReactionTarget(OdinId("frodo.example.com"), commentDrive, comment.globalTransitId!!),
            drainAllRows().single().decodeSetReactions().peer,
        )
    }

    // Our own comment's local copy has no drive owner; the original is on the post's host.
    @Test
    fun toggleReaction_onOurOwnCommentsLocalCopy_goesToThePostsHost() = runFeedTest {
        val post = feedReferencePost()
        val comment = peerComment(post).copy(driveOwnerOdinId = null)

        service().toggleReaction(post, comment, "❤️", reacted = true)
        advanceUntilIdle()

        assertEquals(
            PeerReactionTarget(OdinId("frodo.example.com"), FeedProtocol.PublicChannelDriveAlias, comment.globalTransitId!!),
            drainAllRows().single().decodeSetReactions().peer,
        )
    }

    @Test
    fun toggleReaction_onTwoCopiesOfOneComment_keepsOnlyTheLatestState() = runFeedTest {
        val post = feedReferencePost()
        val authorsCopy = peerComment(post)
        val localCopy = authorsCopy.copy(fileId = Uuid.random(), driveOwnerOdinId = null)

        service().toggleReaction(post, authorsCopy, "❤️", reacted = true)
        service().toggleReaction(post, localCopy, "❤️", reacted = false)
        advanceUntilIdle()

        val request = drainAllRows().single().decodeSetReactions()
        assertEquals(emptyList(), request.add)
        assertEquals(listOf(OdinSystemSerializer.serialize(ReactionContent("❤️"))), request.remove)
    }

    @Test
    fun ownReactions_onACommentOfAFollowedPost_areReadFromTheOriginal() = runFeedTest {
        val post = feedReferencePost()
        val comment = peerComment(post)

        assertEquals(listOf("❤️"), service(body = """["{\"emoji\":\"❤️\"}"]""").ownReactions(post, comment))
        assertEquals(
            listOf("/api/v2/peer/frodo.example.com/drives/${FeedProtocol.PublicChannelDriveAlias}/files/by-gtid/${comment.globalTransitId}/reactions/listbyidentity"),
            requested,
        )
    }

    @Test
    fun toggleReaction_stillDeclines_whenAnOwnPostIsMissingLocally() = runFeedTest {
        val orphan = feedReferencePost().copy(id = Uuid.random(), driveId = FeedProtocol.PublicChannelDriveAlias)

        service().toggleReaction(orphan, "❤️", reacted = true)
        advanceUntilIdle()

        assertEquals(0L, env.outboxCount())
    }

    private fun Outbox.decodeSetReactions(): SetReactionsOutboxRequest {
        assertEquals(DriveOutboxUploader.SetReactions, uploadType)
        return OdinSystemSerializer.deserialize(json.decodeToString())
    }

    private fun feedReferencePost() = Uuid.random().let { globalTransitId -> FeedPostItem(
        // Feed references carry no uniqueId, so the id IS the globalTransitId (FeedModels).
        id = globalTransitId,
        fileId = Uuid.random(),
        globalTransitId = globalTransitId,
        driveId = feedDrive,
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        payloads = emptyList(),
        caption = "a followed post",
        type = PostType.Tweet,
        channelId = FeedProtocol.PublicChannelDriveAlias.toString(),
        slug = "a-followed-post",
        reactAccess = ReactAccess.All,
        embeddedPost = null,
        userDateMs = 0,
        createdMs = 0,
        previewThumbnail = null,
        reactionPreview = null,
        senderOdinId = OdinId("frodo.example.com"),
        originalAuthor = OdinId("frodo.example.com"),
        versionTag = null,
        ownReactions = emptyList(),
        commentCount = 0,
        isEncrypted = false,
        acl = null,
    ) }

    private fun peerComment(post: FeedPostItem) = PostCommentItem(
        id = Uuid.random(),
        postId = post.id,
        senderOdinId = OdinId("sam.example.com"),
        originalAuthor = OdinId("sam.example.com"),
        body = "a comment",
        mediaPayloadKey = null,
        replyToId = null,
        userDateMs = 0,
        createdMs = 0,
        fileId = Uuid.random(),
        driveId = FeedProtocol.PublicChannelDriveAlias,
        globalTransitId = Uuid.random(),
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        isEncrypted = false,
        payloads = emptyList(),
        previewThumbnail = null,
        versionTag = null,
        reactionPreview = null,
        ownReactions = emptyList(),
        driveOwnerOdinId = OdinId("frodo.example.com"),
    )

    private suspend fun drainAllRows(): List<Outbox> {
        val seen = mutableListOf<Outbox>()
        while (true) {
            val row = env.databaseManager.outbox.checkout() ?: break
            seen.add(row)
        }
        return seen
    }
}
