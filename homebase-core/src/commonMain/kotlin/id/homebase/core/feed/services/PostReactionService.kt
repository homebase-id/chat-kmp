package id.homebase.core.feed.services

import id.homebase.core.config.FEED_APP
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.files.ReactionEntry
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.files.reactions.DriveFileGroupReactionProvider
import id.homebase.api.client.drives.files.reactions.PeerReactionTarget
import id.homebase.api.client.drives.files.reactions.ReactionContent
import id.homebase.api.client.drives.files.reactions.SetReactionsOutboxRequest
import id.homebase.api.client.drives.files.reactions.ToggleReactionResult
import id.homebase.api.client.drives.files.reactions.ToggleReactionResultType
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.Md5
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.enqueued
import id.homebase.api.util.codePointCount
import id.homebase.chat.services.outbox.MutationOutcome
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.core.config.feedLabeledDrive
import id.homebase.core.widget.EmojiReaction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

// Reactions target our copy by (driveId, fileId); a followed post's original is also named by its globalTransitId.
class PostReactionService(
    private val reactionProvider: DriveFileGroupReactionProvider,
    private val optimisticWriter: OptimisticWriter,
    private val outboxSync: OutboxSync,
    private val credentialsManager: CredentialsManager,
    // Feed's sign-in, read again when a start with a locked keychain couldn't.
    private val loadFeedSignIn: suspend () -> Unit = {},
) {
    private suspend fun reactions(): DriveFileGroupReactionProvider = reactionProvider.also { loadFeedSignIn() }


    companion object {
        private const val TAG = "PostReactionService"
        private const val MaxEmojiCodePoints = 12
    }

    private val feedDrive = feedLabeledDrive.drive.alias

    private val followedPostEnqueue = Mutex()

    private fun isFollowedPost(post: FeedPostItem): Boolean = post.driveId == feedDrive

    // A followed post is set to [reacted], the state the caller now shows: there is no toggle over peer.
    suspend fun toggleReaction(post: FeedPostItem, emoji: String, reacted: Boolean): ToggleReactionResult {
        if (isFollowedPost(post)) {
            return setReaction(reactionTarget(post.driveId, post.fileId, peer = peerTarget(post)), emoji, reacted)
        }
        return toggleInternal(
            driveId = post.driveId,
            targetUniqueId = post.id,
            authorOdinId = post.authorOdinId,
            emoji = emoji,
        )
    }

    private fun reactionTarget(
        driveId: Uuid,
        fileId: Uuid,
        peer: PeerReactionTarget? = null,
        fileSystemType: FileSystemType? = null,
    ) = SetReactionsOutboxRequest(
        driveId, fileId, emptyList(), emptyList(), emptyList(), peer, fileSystemType, app = peer?.let { FEED_APP.slug },
    )

    private suspend fun setReaction(target: SetReactionsOutboxRequest, emoji: String, reacted: Boolean): ToggleReactionResult {
        require(isValidEmoji(emoji)) { "not a reaction emoji" }
        val reactionJson = OdinSystemSerializer.serialize(ReactionContent(emoji = emoji))
        val reaction = listOf(reactionJson)
        val request = target.copy(
            add = if (reacted) reaction else emptyList(),
            remove = if (reacted) emptyList() else reaction,
        )
        val rowKey = Md5.toGuidId("post-reaction:${target.fileId}:$reactionJson")
        // replaceEnqueue isn't atomic: unserialised, two quick taps can land in either order.
        val enqueued = followedPostEnqueue.withLock { outboxSync.replaceEnqueue(request, uniqueId = rowKey) }
        check(enqueued.enqueued) { "outbox enqueue -> $enqueued" }
        return ToggleReactionResult(
            resultType = if (reacted) ToggleReactionResultType.Added else ToggleReactionResultType.Deleted,
        )
    }

    // The web's rule: the original's host from dataSource, else the author on the channel the post names.
    private fun peerTarget(post: FeedPostItem): PeerReactionTarget {
        val source = post.dataSource?.takeIf { it.payloadsAreRemote }
        return PeerReactionTarget(
            odinId = source?.let { OdinId(it.identity) }
                ?: checkNotNull(post.authorOdinId) { "followed post ${post.id} has no author" },
            driveId = source?.driveId ?: post.channelId.toUuidOrNull() ?: FeedProtocol.PublicChannelDriveAlias,
            globalTransitId = checkNotNull(post.globalTransitId) { "followed post ${post.id} has no globalTransitId" },
        )
    }

    // On our own post the comment is in our drive's Comment file system, where most have no local row to toggle.
    private fun commentTarget(post: FeedPostItem, comment: PostCommentItem): SetReactionsOutboxRequest =
        if (isFollowedPost(post)) {
            // By comment id, which both copies of our own comment share; their fileIds differ.
            reactionTarget(post.driveId, comment.id, peer = commentPeerTarget(post, comment))
        } else {
            // Until the upload lands, fileId is a client id the server has never seen.
            checkNotNull(comment.globalTransitId) { "comment ${comment.id} is not uploaded yet" }
            reactionTarget(comment.driveId, comment.fileId, fileSystemType = FileSystemType.Comment)
        }

    // An older comment on our own post is a Standard file with a local row.
    private fun togglesLocally(post: FeedPostItem, comment: PostCommentItem) =
        !isFollowedPost(post) && !comment.inCommentFileSystem

    // Where the comment was read from when it came over peer, else where PostCommentsService uploaded our own.
    private fun commentPeerTarget(post: FeedPostItem, comment: PostCommentItem): PeerReactionTarget {
        val globalTransitId = checkNotNull(comment.globalTransitId) { "comment ${comment.id} has no globalTransitId" }
        comment.driveOwnerOdinId?.let { return PeerReactionTarget(it, comment.driveId, globalTransitId) }
        return PeerReactionTarget(
            odinId = checkNotNull(post.authorOdinId) { "followed post ${post.id} has no author" },
            driveId = post.channelId.toUuidOrNull() ?: FeedProtocol.PublicChannelDriveAlias,
            globalTransitId = globalTransitId,
        )
    }

    // No local row holds these, and every screen showing the post must flip the same state.
    private val _commentOwnReactions = MutableStateFlow<Map<Uuid, List<String>>>(emptyMap())
    val commentOwnReactions: StateFlow<Map<Uuid, List<String>>> = _commentOwnReactions.asStateFlow()

    private val commentToggle = Mutex()
    private val commentsSetHere = mutableSetOf<Uuid>()

    suspend fun toggleReaction(post: FeedPostItem, comment: PostCommentItem, emoji: String): ToggleReactionResult {
        if (togglesLocally(post, comment)) {
            return toggleInternal(
                driveId = comment.driveId,
                targetUniqueId = comment.id,
                authorOdinId = comment.authorOdinId,
                emoji = emoji,
            )
        }
        val self = forgetOtherIdentity()
        // Read outside the lock so one slow host doesn't stall every other tap. Only state this process set is
        // trusted over a fresh read: a background read can be stale against another device.
        val fresh = if (comment.id in commentsSetHere) null else readOwnReactions(post, comment)
        // Serialised so each tap flips the state the previous one left, and a failure restores exactly its own.
        return commentToggle.withLock {
            check(self == commentOwnReactionsOf) { "signed-in identity changed during the tap" }
            val firstSet = commentsSetHere.add(comment.id)
            val held = if (firstSet) fresh ?: readOwnReactions(post, comment) else _commentOwnReactions.value[comment.id].orEmpty()
            val reacted = emoji !in held
            _commentOwnReactions.update { it + (comment.id to if (reacted) held + emoji else held - emoji) }
            try {
                setReaction(commentTarget(post, comment), emoji, reacted)
            } catch (e: Exception) {
                if (self == commentOwnReactionsOf) {
                    _commentOwnReactions.update { it + (comment.id to held) }
                    if (firstSet) commentsSetHere -= comment.id
                }
                throw e
            }
        }
    }

    // For display, once per comment; a tap reads again unless this process set it.
    suspend fun resolveOwnReactions(post: FeedPostItem, comment: PostCommentItem) {
        if (togglesLocally(post, comment)) return
        val self = forgetOtherIdentity()
        if (comment.id in _commentOwnReactions.value) return
        val own = readOwnReactions(post, comment)
        if (self != commentOwnReactionsOf) return
        _commentOwnReactions.update { if (comment.id in it) it else it + (comment.id to own) }
    }

    // A singleton outlives a sign-out; another identity's reactions must not light up.
    private var commentOwnReactionsOf: OdinId? = null

    private suspend fun forgetOtherIdentity(): OdinId {
        val self = credentialsManager.requireActiveCredentials().domain
        if (self == commentOwnReactionsOf) return self
        commentOwnReactionsOf = self
        _commentOwnReactions.value = emptyMap()
        commentsSetHere.clear()
        return self
    }

    // Throws without credentials: an empty list would be kept as "resolved, not reacted".
    private suspend fun readOwnReactions(post: FeedPostItem, comment: PostCommentItem): List<String> {
        val self = credentialsManager.requireActiveCredentials().domain
        val target = commentTarget(post, comment)
        target.peer?.let { return peerOwnReactions(it, self) }
        return reactions().listReactionsByIdentity(target.driveId, target.fileId, self, target.fileSystemType).emojis()
    }

    private suspend fun peerOwnReactions(target: PeerReactionTarget, self: OdinId): List<String> =
        reactions().listPeerReactionsByIdentity(target, self).emojis()

    private fun List<String>.emojis() = mapNotNull(::decodeReactionEmoji).distinct()

    // Throws on a refused enqueue so the caller can undo its optimistic flip; the local row is untouched by then.
    private suspend fun toggleInternal(
        driveId: Uuid,
        targetUniqueId: Uuid,
        authorOdinId: OdinId?,
        emoji: String,
    ): ToggleReactionResult {
        require(isValidEmoji(emoji)) { "not a reaction emoji" }

        val reactionJson = OdinSystemSerializer.serialize(ReactionContent(emoji = emoji))

        val recipients = resolveRecipients(authorOdinId)
        val (resultType, outcome) = optimisticWriter.toggleReaction(
            driveId, targetUniqueId, reactionJson,
        ) { recipients }
        when (outcome) {
            MutationOutcome.Queued -> Unit
            is MutationOutcome.Refused -> throw IllegalStateException("outbox enqueue refused", outcome.cause)
            MutationOutcome.NoRow -> Unit
        }
        return ToggleReactionResult(resultType = resultType)
    }


    suspend fun reactionSummary(post: FeedPostItem): PostReactionSummary =
        summaryFor(post.driveId, post.fileId)

    suspend fun reactionSummary(comment: PostCommentItem): PostReactionSummary =
        summaryFor(comment.driveId, comment.fileId)

    // Read fresh rather than off the header's reactionPreview, which never reflects reactions that landed
    // after the post was aggregated into the feed.
    suspend fun liveReactionSummary(post: FeedPostItem): ReactionSummary {
        val response = reactions().getReactionSummary(post.driveId, post.fileId)
        return ReactionSummary(
            reactions = response.reactions.associate { (raw, count) ->
                raw to ReactionEntry(key = raw, count = count, reactionContent = raw)
            },
        )
    }

    private suspend fun summaryFor(driveId: Uuid, fileId: Uuid): PostReactionSummary {
        val response = reactions().getReactionSummary(driveId, fileId)
        // Each count names its reaction by the raw reaction JSON; decode it to its emoji glyph.
        val byEmoji = response.reactions.mapNotNull { (raw, count) ->
            decodeReactionEmoji(raw)?.let { it to count }
        }.toMap()
        return PostReactionSummary(byEmoji = byEmoji, total = response.total)
    }

    // The only source: LocalAppMetadata.localReactions is written only by the local optimistic writer and is
    // null on every post header, so without this the like button can never render active.
    suspend fun ownReactions(post: FeedPostItem): List<String> {
        val self = credentialsManager.getActiveCredentials()?.domain ?: return emptyList()
        if (isFollowedPost(post)) return peerOwnReactions(peerTarget(post), self)
        return listReactors(post, null).filter { it.odinId == self }.map { it.emoji }.distinct()
    }

    suspend fun listReactors(post: FeedPostItem, emoji: String? = null): List<EmojiReaction> {
        if (!isFollowedPost(post)) return reactorsFor(post.driveId, post.fileId, post.id, emoji)
        return reactions().listPeerReactions(peerTarget(post)).mapNotNull {
            val glyph = decodeReactionEmoji(it.reactionContent) ?: return@mapNotNull null
            if (emoji != null && glyph != emoji) return@mapNotNull null
            EmojiReaction(messageId = post.id, odinId = it.odinId, created = UnixTimeUtc(it.created), emoji = glyph)
        }
    }

    suspend fun listReactors(comment: PostCommentItem, emoji: String? = null): List<EmojiReaction> =
        reactorsFor(comment.driveId, comment.fileId, comment.id, emoji)

    private suspend fun reactorsFor(
        driveId: Uuid,
        fileId: Uuid,
        targetUniqueId: Uuid,
        emoji: String?,
    ): List<EmojiReaction> {
        val response = reactions().listReactions(driveId, fileId)
        return response.reactions.mapNotNull {
            val glyph = decodeReactionEmoji(it.reactionContent) ?: return@mapNotNull null
            if (emoji != null && glyph != emoji) return@mapNotNull null
            EmojiReaction(
                messageId = targetUniqueId,
                odinId = it.odinId,
                created = UnixTimeUtc(it.created),
                emoji = glyph,
            )
        }
    }


    // Code points, not UTF-16 units: a ZWJ sequence is 8 code points but 11 units, and a length cap
    // rejected 16 of the 1949 emoji outright.
    private fun isValidEmoji(input: String?): Boolean =
        !input.isNullOrBlank() && input.codePointCount() <= MaxEmojiCodePoints

    // Callers must pass authorOdinId (originalAuthor ?: senderOdinId): the server STRIPS senderOdinId on a
    // follower's copy, so resolving from it alone queues the reaction for nobody.
    private suspend fun resolveRecipients(authorOdinId: OdinId?): List<OdinId> {
        val self = credentialsManager.requireActiveCredentials().domain
        return listOfNotNull(authorOdinId).filterNot { it == self }
    }
}

data class PostReactionSummary(
    val byEmoji: Map<String, Int>,
    val total: Int,
)

// The header preview is server-maintained and kept in step by the author's distribution even on a followed
// post; a listReactors read is capped at one page.
fun ReactionSummary?.emojiCounts(): Map<String, Int> {
    val entries = this?.reactions?.values ?: return emptyMap()
    val counts = mutableMapOf<String, Int>()
    entries.forEach { entry ->
        val glyph = decodeReactionEmoji(entry.reactionContent)?.takeUnless { it.startsWith('_') }
            ?: return@forEach
        counts[glyph] = (counts[glyph] ?: 0) + entry.count
    }
    return counts
}

// Costs one roster read per post, so it is gated three ways: a post with no reactions is skipped outright
// (~80% of the timeline), only the first `limit` posts are considered, and a resolved post is pinned to the
// header snapshot it came from so re-emission never refetches. Not thread-safe — drive from one dispatcher.
class PostOwnReactionResolver(private val reactions: PostReactionService) {

    private companion object {
        private const val TAG = "PostOwnReactionResolver"
    }

    private val _ownReactions = MutableStateFlow<Map<Uuid, List<String>>>(emptyMap())

    val ownReactions: StateFlow<Map<Uuid, List<String>>> = _ownReactions.asStateFlow()

    private val resolvedFrom = mutableMapOf<Uuid, ReactionSummary?>()

    private val inFlight = mutableSetOf<Uuid>()

    private val localFlips = mutableMapOf<Uuid, Int>()

    suspend fun resolve(posts: List<FeedPostItem>, limit: Int) {
        val pending = posts.take(limit).filter(::needsResolve)
        if (pending.isEmpty()) return
        pending.forEach { inFlight += it.fileId }
        try {
            for (post in pending) {
                val flipsBefore = localFlips[post.fileId]
                val own = runCatching { reactions.ownReactions(post) }
                    .onFailure {
                        Logger.w(throwable = it, tag = TAG) {
                            "own-reaction read failed for post=${post.id}: ${it.message}"
                        }
                    }
                    .getOrNull() ?: continue
                // A toggle made during the read is newer than the server's roster, which lacks the queued send.
                if (localFlips[post.fileId] != flipsBefore) continue
                resolvedFrom[post.fileId] = post.reactionPreview
                _ownReactions.update { it + (post.fileId to own) }
            }
        } finally {
            pending.forEach { inFlight -= it.fileId }
        }
    }

    // [post] must be the RAW timeline item, not one already overlaid by [withOwnReactions] — the pinned
    // snapshot has to match what [needsResolve] compares against or the next emission undoes the flip.
    fun applyLocalToggle(post: FeedPostItem, emoji: String): Boolean {
        val current = _ownReactions.value[post.fileId].orEmpty()
        val reacted = emoji !in current
        val next = if (reacted) current + emoji else current - emoji
        resolvedFrom[post.fileId] = post.reactionPreview
        localFlips[post.fileId] = (localFlips[post.fileId] ?: 0) + 1
        _ownReactions.update { it + (post.fileId to next) }
        return reacted
    }

    private fun needsResolve(post: FeedPostItem): Boolean =
        !post.reactionPreview?.reactions.isNullOrEmpty() &&
            post.fileId !in inFlight &&
            resolvedFrom[post.fileId] != post.reactionPreview
}

// One-directional: never lowers a count, never blanks a row, so an unresolved post ([own] null) renders as before.
fun FeedPostItem.withOwnReactions(own: List<String>?): FeedPostItem {
    if (own.isNullOrEmpty()) return this
    return copy(ownReactions = own, reactionPreview = reactionPreview.including(own))
}

// [own] null is unresolved; an empty list is resolved and replaces whatever our local copy held.
fun PostCommentItem.withOwnReactions(own: List<String>?): PostCommentItem {
    if (own == null) return this
    return copy(ownReactions = own, reactionPreview = reactionPreview.including(own))
}

private fun ReactionSummary?.including(own: List<String>): ReactionSummary? {
    val listed = this?.reactions?.values
        ?.mapNotNull { decodeReactionEmoji(it.reactionContent) }
        .orEmpty()
        .toSet()
    val missing = own.filterNot { it in listed }.associate { glyph ->
        val raw = OdinSystemSerializer.serialize(ReactionContent(emoji = glyph))
        raw to ReactionEntry(key = raw, count = 1, reactionContent = raw)
    }
    if (missing.isEmpty()) return this
    return (this ?: ReactionSummary()).copy(reactions = this?.reactions.orEmpty() + missing)
}
