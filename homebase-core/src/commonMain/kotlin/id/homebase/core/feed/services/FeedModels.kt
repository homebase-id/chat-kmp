package id.homebase.core.feed.services

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.CommentPreview
import id.homebase.api.client.drives.files.DataSource
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.files.reactions.ReactionContent
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.client.payload.PeerFileRef
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.core.config.FEED_APP
import kotlin.uuid.Uuid

// Envelope identity ([senderOdinId], [originalAuthor], [createdMs]) comes from the HomebaseFile, never the
// descriptor. [keyHeader] and [payloads] stay raw so the media widgets can render encrypted payloads directly.
data class FeedPostItem(
    val id: Uuid,
    val fileId: Uuid,
    val globalTransitId: Uuid?,
    val driveId: Uuid,
    val keyHeader: KeyHeader,
    val payloads: List<PayloadDescriptor>,
    val caption: String,
    val type: PostType,
    val channelId: String,
    val slug: String,
    val reactAccess: ReactAccess,
    val embeddedPost: EmbeddedPost?,
    val userDateMs: Long,
    /** Drives the timeline sort; [userDateMs] can be backdated. */
    val createdMs: Long,
    val previewThumbnail: EmbeddedThumb?,
    val reactionPreview: ReactionSummary?,
    /** Null on the author's own drive copy. */
    val senderOdinId: OdinId?,
    val originalAuthor: OdinId?,
    /** Required to submit an in-place edit. Null on an optimistic write. */
    val versionTag: Uuid?,
    val ownReactions: List<String>,
    val commentCount: Int,
    val isEncrypted: Boolean,
    val acl: AccessControlList?,
    val articleHeader: PayloadDescriptor? = null,
    val articleSummary: String? = null,
    /** On a followed post: the identity and drive hosting the original, which on a collaborative channel isn't the writer's. */
    val dataSource: DataSource? = null,
)

// originalAuthor is set on the author's own copy; a post aggregated onto someone else's feed drive carries
// senderOdinId instead.
val FeedPostItem.authorOdinId: OdinId? get() = originalAuthor ?: senderOdinId

val PostCommentItem.authorOdinId: OdinId? get() = originalAuthor ?: senderOdinId

val FeedPostItem.permalink: String? get() = authorOdinId?.let { "https://${it.domainName}/posts/$channelId/$slug" }

// An encrypted post's link opens for nobody else.
fun FeedPostItem.shareAction(share: (String) -> Unit): (() -> Unit)? =
    permalink?.takeUnless { isEncrypted || slug.isBlank() }?.let { link -> { share(link) } }

fun FeedPostItem.isAuthoredBy(self: OdinId?): Boolean = self != null && authorOdinId == self

fun PostCommentItem.isAuthoredBy(self: OdinId?): Boolean = self != null && authorOdinId == self

// Mirrors the web's AclSummary: unknown/blank security groups fall back to [Owner], the narrowest reading, so
// a post is never labelled more public than it is.
enum class PostAudience {
    Public,
    Authenticated,
    AutoConnected,
    Connections,
    Circles,
    Owner,
}

val PostAudience.isRestricted: Boolean
    get() = this != PostAudience.Public && this != PostAudience.Authenticated

// A file with no ACL at all is public — that's how the server represents an anonymous-readable file.
// Deliberately not routed through [SecurityGroupType.fromString], which defaults unknown values to Anonymous
// and would label a post public that we can't actually classify.
fun AccessControlList?.toPostAudience(): PostAudience {
    if (this == null) return PostAudience.Public
    return when (requiredSecurityGroup?.lowercase()) {
        SecurityGroupType.Anonymous.value -> PostAudience.Public
        SecurityGroupType.Authenticated.value -> PostAudience.Authenticated
        SecurityGroupType.AutoConnected.value -> PostAudience.AutoConnected
        SecurityGroupType.Connected.value ->
            if (circleIdList.isNullOrEmpty()) PostAudience.Connections else PostAudience.Circles
        else -> PostAudience.Owner
    }
}

fun postAcl(audience: PostAudience, circleIds: List<String> = emptyList()): AccessControlList = when (audience) {
    PostAudience.Public -> AccessControlList(requiredSecurityGroup = SecurityGroupType.Anonymous.value)
    PostAudience.Authenticated -> AccessControlList(requiredSecurityGroup = SecurityGroupType.Authenticated.value)
    PostAudience.AutoConnected -> AccessControlList(requiredSecurityGroup = SecurityGroupType.AutoConnected.value)
    PostAudience.Connections -> AccessControlList(requiredSecurityGroup = SecurityGroupType.Connected.value)
    PostAudience.Circles -> {
        require(circleIds.isNotEmpty()) { "a circles post needs at least one circle" }
        AccessControlList(requiredSecurityGroup = SecurityGroupType.Connected.value, circleIdList = circleIds)
    }
    PostAudience.Owner -> AccessControlList(requiredSecurityGroup = SecurityGroupType.Owner.value)
}

// Threading is strictly one level — a reply carries its parent comment id in [replyToId].
data class PostCommentItem(
    val id: Uuid,
    val postId: Uuid,
    val senderOdinId: OdinId?,
    val originalAuthor: OdinId?,
    val body: String,
    val mediaPayloadKey: String?,
    val replyToId: Uuid?,
    val userDateMs: Long,
    val createdMs: Long,
    val fileId: Uuid,
    val driveId: Uuid,
    val globalTransitId: Uuid?,
    val keyHeader: KeyHeader,
    /** Whether the server stores the file encrypted: its payloads then need [keyHeader] and their own IVs. */
    val isEncrypted: Boolean,
    val payloads: List<PayloadDescriptor>,
    val previewThumbnail: EmbeddedThumb?,
    val versionTag: Uuid?,
    val reactionPreview: ReactionSummary?,
    val ownReactions: List<String>,
    /** Non-null for a server copy, whose media is read by globalTransitId from this identity's drive. */
    val driveOwnerOdinId: OdinId? = null,
    val inCommentFileSystem: Boolean = false,
)

val PostCommentItem.threadRootId: Uuid get() = replyToId ?: id

// The web nests a reply under the comment whose globalTransitId it references; null when the root isn't loaded.
fun PostCommentItem.threadRootIn(comments: List<PostCommentItem>): PostCommentItem? =
    if (replyToId == null) this else comments.firstOrNull { it.id == replyToId }

// Returns null only when the file carries neither a uniqueId nor a globalTransitId. A failed [PostContent]
// parse yields a best-effort item rather than dropping the post entirely.
fun HomebaseFile.toFeedPostItem(): FeedPostItem? {
    val appData = fileMetadata.appData
    // Posts from followed identities are aggregated onto the feed drive as references carrying only a
    // globalTransitId. Both values stably identify the post for dedup; they never collide.
    val uniqueId = appData.uniqueId ?: fileMetadata.globalTransitId ?: return null
    val content = appData.content?.let { raw ->
        runCatching { OdinSystemSerializer.deserialize<PostContent>(raw) }
            .onFailure { Logger.w(tag = "FeedModels") { "PostContent parse failed: ${it.message}" } }
            .getOrNull()
    }
    val ownReactions = fileMetadata.localAppData?.localReactions
        ?.mapNotNull { raw -> decodeReactionEmoji(raw) }
        .orEmpty()
    val article = content?.takeIf { it.type == PostType.Article }
    return FeedPostItem(
        id = uniqueId,
        fileId = fileId,
        globalTransitId = fileMetadata.globalTransitId,
        driveId = driveId,
        keyHeader = keyHeader,
        payloads = fileMetadata.payloads.orEmpty(),
        caption = content?.caption.orEmpty(),
        type = content?.type ?: PostType.Tweet,
        channelId = content?.channelId.orEmpty(),
        slug = content?.slug.orEmpty(),
        reactAccess = content?.reactAccess ?: ReactAccess.All,
        embeddedPost = content?.embeddedPost,
        userDateMs = sqlUserDateMs(),
        createdMs = fileMetadata.created.milliseconds,
        previewThumbnail = appData.previewThumbnail,
        reactionPreview = fileMetadata.reactionPreview,
        senderOdinId = fileMetadata.senderOdinId,
        originalAuthor = fileMetadata.originalAuthor,
        versionTag = fileMetadata.versionTag,
        ownReactions = ownReactions,
        commentCount = fileMetadata.reactionPreview?.totalCommentCount ?: 0,
        isEncrypted = serverFileIsEncrypted,
        acl = serverMetadata.accessControlList,
        // The web's teaser shows an image cover only; a video hero would draw as a player that opens the article.
        articleHeader = article?.let { ownPrimaryMedia(it) }?.takeIf { it.isImage() },
        articleSummary = article?.articleSummary(),
        dataSource = fileMetadata.dataSource,
    )
}

private val primaryMediaKinds = setOf("image", "video")

// Media on another file would need that file's own payload descriptor, so only this file's payloads count.
internal fun HomebaseFile.ownPrimaryMedia(content: PostContent): PayloadDescriptor? {
    val media = content.primaryMediaFile ?: return null
    if (media.type.substringBefore('/').lowercase() !in primaryMediaKinds) return null
    val mediaFileId = media.fileId?.ifBlank { null }
    if (mediaFileId != null && !mediaFileId.replace("-", "").equals(fileId.toHexString(), ignoreCase = true)) {
        return null
    }
    return fileMetadata.getPayloadDescriptor(media.fileKey)
}

// The parent post id is the file's groupId for a top-level comment; for a reply the groupId is the parent
// comment id, exposed as [replyToId]. [topLevelPostId] is the post the surrounding query was scoped to.
fun HomebaseFile.toCommentItem(
    topLevelPostId: Uuid,
    driveOwnerOdinId: OdinId? = null,
    // A server-side comment is grouped under the post's globalTransitId, not our own post's uniqueId.
    topLevelGroupId: Uuid = topLevelPostId,
): PostCommentItem? {
    val appData = fileMetadata.appData
    val uniqueId = appData.uniqueId ?: return null
    val groupId = appData.groupId ?: return null
    val content = appData.content?.let { raw ->
        runCatching { OdinSystemSerializer.deserialize<PostCommentContent>(raw) }.getOrNull()
    }
    val isReply = groupId != topLevelGroupId
    val ownReactions = fileMetadata.localAppData?.localReactions
        ?.mapNotNull { raw -> decodeReactionEmoji(raw) }
        .orEmpty()
    return PostCommentItem(
        id = uniqueId,
        postId = topLevelPostId,
        senderOdinId = fileMetadata.senderOdinId,
        originalAuthor = fileMetadata.originalAuthor,
        body = content?.body.orEmpty(),
        mediaPayloadKey = content?.mediaPayloadKey,
        replyToId = if (isReply) groupId else null,
        userDateMs = sqlUserDateMs(),
        createdMs = fileMetadata.created.milliseconds,
        fileId = fileId,
        driveId = driveId,
        globalTransitId = fileMetadata.globalTransitId,
        keyHeader = keyHeader,
        isEncrypted = serverFileIsEncrypted,
        payloads = fileMetadata.payloads.orEmpty(),
        previewThumbnail = appData.previewThumbnail,
        versionTag = fileMetadata.versionTag,
        reactionPreview = fileMetadata.reactionPreview,
        ownReactions = ownReactions,
        driveOwnerOdinId = driveOwnerOdinId,
        inCommentFileSystem = isCommentFile,
    )
}

// Our optimistic row of a Comment-file-system comment stays Standard; its referencedFile marks it.
internal val HomebaseFile.isCommentFile get() =
    fileSystemType == FileSystemType.Comment || fileMetadata.referencedFile != null

/** Decode a reaction's stored `reactionContent` JSON to its bare emoji glyph, or null on failure. */
internal fun decodeReactionEmoji(reactionContent: String): String? = runCatching {
    OdinSystemSerializer.deserialize<ReactionContent>(reactionContent).emoji
}.getOrNull()

/** [CommentPreview.content] is raw [PostCommentContent] JSON, not text — parse out the body. */
fun CommentPreview.previewBody(): String {
    if (isEncrypted || content.isBlank()) return ""
    return runCatching {
        OdinSystemSerializer.deserialize<PostCommentContent>(content).body
    }.getOrDefault("")
}

// odin-core stamps the preview's odinId with whoever last touched the comment (a reactor, or the post owner for an
// inbox-routed comment); the author in the content is the web's source too.
fun CommentPreview.previewAuthor(): String {
    val claimed = if (isEncrypted || content.isBlank()) null else runCatching {
        OdinSystemSerializer.deserialize<PostCommentContent>(content).authorOdinId
    }.getOrNull()
    return claimed?.takeIf { OdinId.isValid(it) } ?: odinId
}

class PostMediaSource(val driveId: Uuid, val peer: PeerFileRef?)

fun feedPeerRef(odinId: OdinId, globalTransitId: Uuid) = PeerFileRef(odinId, globalTransitId, FEED_APP.slug)

// A followed identity's media lives on the author's channel drive, so a received post (non-null senderOdinId)
// reads over peer by globalTransitId; our own posts stay on the local driveId.
fun FeedPostItem.mediaSource(): PostMediaSource {
    val channelDriveAlias = runCatching { Uuid.parse(channelId) }.getOrNull()
    val sender = senderOdinId
    val gtid = globalTransitId
    return if (sender != null && gtid != null && channelDriveAlias != null) {
        PostMediaSource(channelDriveAlias, feedPeerRef(sender, gtid))
    } else {
        PostMediaSource(driveId, null)
    }
}

fun FeedPostItem.toEmbeddedPostJson(): String {
    val author = authorOdinId
    val thumbJson = previewThumbnail?.let {
        OdinSystemSerializer.json.encodeToJsonElement(EmbeddedThumb.serializer(), it)
    }
    val embedded = EmbeddedPost(
        authorOdinId = author?.domainName,
        caption = caption.ifBlank { null },
        type = type,
        channelId = channelId.ifBlank { null },
        fileId = fileId.toString(),
        globalTransitId = globalTransitId?.toString(),
        permalink = permalink,
        userDate = userDateMs.takeIf { it > 0L },
        // An article's other payloads are its inline images; a quote shows only the cover.
        payloads = (if (type == PostType.Article) listOfNotNull(articleHeader) else payloads.take(FeedProtocol.MaxEmbeddedPayloads))
            .ifEmpty { null },
        primaryMediaFile = articleHeader?.let { PrimaryMediaFile(fileKey = it.key, type = it.contentType.orEmpty()) },
        previewThumbnail = thumbJson,
        abstract = articleSummary,
    )
    return OdinSystemSerializer.json.encodeToString(EmbeddedPost.serializer(), embedded)
}
