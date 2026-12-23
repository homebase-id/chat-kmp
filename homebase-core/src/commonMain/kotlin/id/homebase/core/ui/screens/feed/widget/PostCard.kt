package id.homebase.core.ui.screens.feed.widget

import id.homebase.api.client.payload.PeerFileRef
import id.homebase.api.util.markdownToPlainPreview
import id.homebase.chat.services.builder.linkPreviews
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.widget.LinkPreviewCard
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.feed.services.CaptionPreviewCodePoints
import id.homebase.core.feed.services.CanReact
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.authorOdinId
import id.homebase.core.feed.services.mediaSource
import id.homebase.core.feed.services.toPostAudience
import id.homebase.core.feed.services.previewAuthor
import id.homebase.core.feed.services.previewBody
import id.homebase.core.ui.screens.moments.widget.MaxFeedMediaAspect
import id.homebase.core.ui.screens.moments.widget.MomentMediaItem
import id.homebase.core.ui.screens.moments.widget.MomentMediaGallery
import id.homebase.core.ui.screens.moments.widget.feedMediaMaxHeight
import id.homebase.core.ui.navigation.Route
import id.homebase.core.util.formatTimestamp
import id.homebase.core.util.LinkBrowser
import id.homebase.core.util.OpenUrlFailures
import id.homebase.core.util.WarmLinkWhileShown
import id.homebase.core.util.getUriHandler
import id.homebase.core.feed.services.EmbeddedPost
import id.homebase.core.feed.services.toUuidOrNull
import id.homebase.core.feed.services.feedPeerRef
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import id.homebase.api.client.drives.files.ReactionSummary
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.uuid.Uuid
import kotlin.time.Instant
import id.homebase.resources.MR
import id.homebase.resources.feed_article_label
import id.homebase.resources.feed_comment_encrypted
import id.homebase.resources.feed_open_article
import id.homebase.resources.feed_quoted_date
import id.homebase.resources.feed_view_all_comments
import org.jetbrains.compose.resources.stringResource

// Aspect floor (width/height) for a single feed image: a 4:5 frame, the Instagram "portrait max 4:5"
// convention, so the next post always peeks below; the detail view still shows the image uncropped.
internal const val FeedMinMediaAspect = MaxFeedMediaAspect

// Which part of a post a card draws: the post dialog's wide layout puts the media and the rest in separate panes.
enum class PostCardPart { Whole, MediaOnly, WithoutMedia }

// Deliberately NOT a Material Card: each post is a flat full-bleed band on `surface`, and the list separates them.
@Composable
fun PostCard(
    post: FeedPostItem,
    displayName: String,
    channelName: String?,
    onPostClick: () -> Unit,
    onAuthorClick: () -> Unit,
    onMediaClick: (index: Int) -> Unit,
    onToggleReaction: (String) -> Unit,
    onOpenComments: () -> Unit,
    onShowReactors: () -> Unit,
    modifier: Modifier = Modifier,
    onRepost: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onExpandFetchFullText: (suspend () -> String?)? = null,
    embeddedAuthorName: String? = null,
    // Opens a quoted post in the app; without it, or when the embed can't name the post, its web page opens.
    onOpenQuoted: ((Route.PostDetail) -> Unit)? = null,
    displayNames: Map<OdinId, String> = emptyMap(),
    isPublic: Boolean = false,
    isOwnPost: Boolean = false,
    onEditPost: (() -> Unit)? = null,
    onDeletePost: (() -> Unit)? = null,
    onReportPost: (() -> Unit)? = null,
    onBlockAuthor: (() -> Unit)? = null,
    permission: CanReact? = null,
    selfOdinId: OdinId? = null,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    showCommentPreview: Boolean = true,
    // The card's start and end inset; beside, the text starts after the avatar.
    textInset: Dp = 16.dp,
    part: PostCardPart = PostCardPart.Whole,
    // X's list layout; an opened post keeps the avatar in its header.
    avatarBeside: Boolean = true,
) {
    @Composable
    fun media(mediaModifier: Modifier, shape: Shape = RectangleShape) = PostMedia(
        post = post,
        shape = shape,
        // The timeline crops, as X does; an opened post shows the whole picture.
        cropToCell = avatarBeside,
        onMediaClick = onMediaClick,
        onDoubleTapLike = { if (FeedHeart !in post.ownReactions) onToggleReaction(FeedHeart) },
        sharedTransitionScope = sharedTransitionScope,
        animatedVisibilityScope = animatedVisibilityScope,
        modifier = mediaModifier,
    )
    if (part == PostCardPart.MediaOnly) {
        media(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(vertical = 4.dp))
        return
    }
    val beside = avatarBeside && post.authorOdinId != null
    // Beside, everything under the header starts where the header's name does.
    val textStart = if (beside) textInset + PostAvatarSize + PostAvatarGap else textInset
    val textEdges = Modifier.padding(start = textStart, end = textInset)
    // Media runs edge to edge in the opened post, and sits rounded in the text's column beside.
    val mediaEdges = if (beside) textEdges else Modifier
    val mediaShape = if (beside) MaterialTheme.shapes.medium else RectangleShape
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(bottom = 4.dp),
    ) {
        post.authorOdinId?.let { authorOdinId ->
            PostAuthorHeader(
                authorOdinId = authorOdinId,
                displayName = displayName,
                channelName = channelName,
                // userDate (the author's post time), not createdMs — createdMs is the local aggregation time
                // for followed posts and renders wrong dates. createdMs still drives the timeline sort.
                timestampMs = post.userDateMs,
                onAuthorClick = onAuthorClick,
                // Leaves the overflow button's own 12dp, so its glyph (when it has one) sits on the text line.
                modifier = Modifier.padding(start = textInset, end = textInset - 12.dp, top = 8.dp),
                isPublic = isPublic,
                isOwnPost = isOwnPost,
                // Only the author sees the audience: on someone else's post the ACL we hold is just our copy's.
                audience = if (isOwnPost) post.acl.toPostAudience() else null,
                onEditPost = onEditPost,
                onDeletePost = onDeletePost,
                onReportPost = onReportPost,
                onBlockAuthor = onBlockAuthor,
            )
        }

        if (post.type == PostType.Article) {
            ArticleCardBody(
                post = post,
                onClick = onPostClick,
                modifier = textEdges.padding(top = 4.dp, bottom = 8.dp),
            )
        } else {
            // Drop a caption that is nothing but the URL the link card already shows; a URL embedded in real
            // caption text is kept — we don't silently edit the author's words.
            val hasLinkCard = post.payloads.any { it.key == FeedProtocol.LinksPayloadKey }
            val captionIsLoneUrl = post.caption.trim().let { c ->
                c.startsWith("http", ignoreCase = true) && c.none { it.isWhitespace() }
            }
            if (post.caption.isNotBlank() && !(hasLinkCard && captionIsLoneUrl)) {
                PostBody(
                    caption = post.caption,
                    onExpandFetchFullText = onExpandFetchFullText,
                    modifier = textEdges.padding(top = if (beside) 4.dp else 8.dp, bottom = 8.dp),
                )
            }

            post.embeddedPost?.let { embedded ->
                QuotedPost(
                    embedded = embedded,
                    authorName = embeddedAuthorName,
                    selfOdinId = selfOdinId,
                    onOpen = onOpenQuoted,
                    modifier = textEdges.padding(vertical = 4.dp),
                )
            }

            // Mutually exclusive with media: the sender saves one or the other.
            PostLinkPreview(post = post, modifier = textEdges.padding(vertical = 4.dp))

            if (part == PostCardPart.Whole) media(Modifier.fillMaxWidth().padding(top = 4.dp).then(mediaEdges), mediaShape)
        }

        PostInteracts(
            reactionSummary = post.reactionPreview,
            ownReactions = post.ownReactions,
            commentCount = post.commentCount,
            reactAccess = post.reactAccess,
            onToggleReaction = onToggleReaction,
            onOpenComments = onOpenComments,
            onShowReactors = onShowReactors,
            onRepost = onRepost,
            onShare = onShare,
            permission = permission,
            // The icon buttons' own 8dp puts their glyphs on the text line.
            modifier = Modifier.padding(start = textStart - 8.dp, end = textInset - 8.dp, top = 2.dp, bottom = 2.dp),
        )

        if (showCommentPreview) {
            PostCommentPreview(
                summary = post.reactionPreview,
                postHost = post.dataSource?.takeIf { it.payloadsAreRemote && OdinId.isValid(it.identity) }
                    ?.let { OdinId(it.identity) } ?: post.authorOdinId,
                displayNames = displayNames,
                onViewAll = onOpenComments,
                modifier = textEdges.padding(bottom = 6.dp),
            )
        }
    }
}

internal const val ArticleHeaderTag = "articleHeader"
private const val ArticleHeaderAspect = 16f / 9f

@Composable
private fun ArticleCardBody(
    post: FeedPostItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ArticleCard(
        title = post.caption,
        summary = post.articleSummary,
        shape = MaterialTheme.shapes.large,
        header = post.articleHeader?.let { header ->
            { imageModifier ->
                val source = post.mediaSource()
                MomentMediaItem(
                    payload = header,
                    fileId = post.fileId,
                    driveId = source.driveId,
                    previewThumbnail = post.previewThumbnail,
                    keyHeader = post.keyHeader,
                    isEncrypted = post.isEncrypted,
                    modifier = imageModifier,
                    shape = RectangleShape,
                    sharedTransitionScope = null,
                    animatedVisibilityScope = null,
                    messageId = post.id,
                    peer = source.peer,
                )
            }
        },
        onClick = onClick,
        modifier = modifier,
    )
}

@Composable
private fun ArticleCard(
    title: String,
    summary: String?,
    shape: Shape,
    header: (@Composable (Modifier) -> Unit)?,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val openLabel = stringResource(MR.string.feed_open_article)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(
                if (onClick != null) {
                    Modifier.clickable(onClickLabel = openLabel, role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            ),
    ) {
        if (header != null) {
            Box(Modifier.fillMaxWidth().aspectRatio(ArticleHeaderAspect)) {
                // Decorative: the card's own label already says it opens the article.
                header(Modifier.fillMaxSize().clearAndSetSemantics { testTag = ArticleHeaderTag })
                ArticleLabel(
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f)),
                            ),
                        )
                        .padding(start = 12.dp, end = 12.dp, top = 20.dp, bottom = 8.dp),
                )
            }
        }
        if (header == null || title.isNotBlank() || summary != null) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                if (header == null) {
                    ArticleLabel(color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
                }
                if (title.isNotBlank()) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                summary?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ArticleLabel(color: Color, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.Article,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = stringResource(MR.string.feed_article_label),
            style = MaterialTheme.typography.labelMedium,
            color = color,
        )
    }
}

// Read straight from the header's ReactionSummary.comments — server-supplied, no per-post fetch.
@Composable
private fun PostCommentPreview(
    summary: ReactionSummary?,
    postHost: OdinId?,
    displayNames: Map<OdinId, String>,
    onViewAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val encryptedLabel = stringResource(MR.string.feed_comment_encrypted)
    // Drop media-only / unparseable rows rather than show an empty line.
    val shown = summary?.comments.orEmpty()
        .map { comment ->
            val author = comment.previewAuthor(postHost)
            val name = author.takeIf { OdinId.isValid(it) }
                ?.let { displayNames[OdinId(it)]?.takeIf { n -> n.isNotBlank() } }
            (name ?: author) to if (comment.isEncrypted) encryptedLabel else comment.previewBody()
        }
        .filter { it.second.isNotBlank() }
        .takeLast(3)
    if (shown.isEmpty()) return
    Column(modifier = modifier.fillMaxWidth()) {
        shown.forEach { (odinId, body) ->
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(odinId) }
                    append("  ")
                    append(body)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onViewAll)
                    .padding(vertical = 2.dp),
            )
        }
        if (summary != null && summary.totalCommentCount > shown.size) {
            Text(
                text = stringResource(MR.string.feed_view_all_comments),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clickable(onClick = onViewAll)
                    .padding(top = 2.dp),
            )
        }
    }
}

// Renders nothing when the embed yields no author, text or media — a repost of a caption-less photo post
// otherwise landed here as an empty bordered box.
@Composable
internal fun QuotedPost(
    embedded: EmbeddedPost,
    authorName: String?,
    selfOdinId: OdinId? = null,
    onOpen: ((Route.PostDetail) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    // Wire value, unvalidated: OdinId's constructor throws on a non-domain, which inside a LazyColumn item
    // would take the whole timeline down.
    val author = remember(embedded.authorOdinId) {
        embedded.authorOdinId?.takeIf { OdinId.isValid(it) }?.let { OdinId(it) }
    }
    val caption = embedded.caption?.trim().orEmpty()
    val isArticle = embedded.type == PostType.Article
    val summary = embedded.abstract?.trim()?.takeIf { isArticle && it.isNotEmpty() }
    val media = rememberQuotedMedia(embedded, author, selfOdinId)
    val hasText = caption.isNotEmpty() || summary != null
    if (author == null && !hasText && media == null) return

    val uriHandler = getUriHandler()
    val permalink = embedded.permalink?.takeIf { it.startsWith("http", ignoreCase = true) }
    val openSource = onOpen?.let { open -> embedded.detailRoute(author, selfOdinId, permalink)?.let { route -> { open(route) } } }
        ?: permalink?.let { link -> { uriHandler.openUrl(link) } }
    val shape = MaterialTheme.shapes.large

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .then(if (openSource != null) Modifier.clickable(onClick = openSource) else Modifier),
    ) {
        if (author != null) {
            QuotedPostHeader(
                author = author,
                authorName = authorName,
                userDateMs = embedded.userDate,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp),
            )
        }
        val gapAfterHeader = if (author != null) 8.dp else 0.dp
        if (isArticle) {
            if (hasText || media != null) {
                ArticleCard(
                    title = caption,
                    summary = summary,
                    shape = RectangleShape,
                    header = media?.let { cover -> { imageModifier -> QuotedArticleCover(cover, imageModifier) } },
                    modifier = Modifier.padding(top = gapAfterHeader),
                )
            } else {
                Spacer(Modifier.height(10.dp))
            }
        } else {
            if (caption.isNotEmpty()) {
                Text(
                    text = remember(caption) { markdownToPlainPreview(caption, CaptionPreviewCodePoints) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = if (author != null) 4.dp else 10.dp, bottom = 10.dp),
                )
            }
            if (media != null) {
                QuotedPostMedia(
                    media = media,
                    onClick = openSource,
                    modifier = Modifier.padding(top = if (caption.isEmpty()) gapAfterHeader else 0.dp),
                )
            } else if (caption.isEmpty()) {
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun QuotedPostHeader(
    author: OdinId,
    authorName: String?,
    userDateMs: Long?,
    modifier: Modifier = Modifier,
) {
    val name = authorName?.takeIf { it.isNotBlank() } ?: author.domainName
    val handle = author.domainName.takeIf { it != name }
    val date = userDateMs?.takeIf { it > 0L }?.let { formatTimestamp(Instant.fromEpochMilliseconds(it)) }
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        IdentityAvatar(
            odinId = author,
            displayName = name,
            options = AvatarOptions(size = 20.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        val handleStyle = MaterialTheme.typography.bodySmall.toSpanStyle().copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(name) }
                handle?.let { append("  "); withStyle(handleStyle) { append(it) } }
            },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        date?.let {
            Text(
                text = stringResource(MR.string.feed_quoted_date, it),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

// The globalTransitId is what the author's channel can be queried by; the fileId is only the author's own.
// Our own post is read where the app syncs it, the public channel; any other channel of ours opens on the web.
internal fun EmbeddedPost.detailRoute(author: OdinId?, self: OdinId?, permalink: String?): Route.PostDetail? {
    val gtid = globalTransitId?.toUuidOrNull() ?: return null
    val channel = channelId?.toUuidOrNull() ?: return null
    if (author == null) return null
    if (author == self) return Route.PostDetail(gtid.toString()).takeIf { channel == FeedProtocol.PublicChannelDriveAlias }
    return Route.PostDetail(gtid.toString(), author.domainName, channel.toString(), permalink)
}

// An article's payloads are every image inside it; the card shows only the cover, or none.
internal fun EmbeddedPost.quotedMedia(): List<PayloadDescriptor> {
    if (type != PostType.Article) return payloads.orEmpty().filter { it.key.startsWith(FeedProtocol.MediaPayloadKeyPrefix) && !it.isFeedFile() }
    // Web looks the cover up by key alone; Journal's cover key needn't carry the media prefix.
    val coverKey = primaryMediaFile?.fileKey ?: return emptyList()
    return listOfNotNull(payloads?.firstOrNull { it.key == coverKey && it.isImage() })
}

private class QuotedMedia(
    val payloads: List<PayloadDescriptor>,
    val fileId: Uuid,
    val driveId: Uuid,
    val thumb: EmbeddedThumb?,
    val peer: PeerFileRef?,
)

// The quoted post's bytes live on the SOURCE author's drive — a third identity — so this reads over peer by
// the embed's globalTransitId. Older/trimmed embeds carry no payload list at all.
@Composable
private fun rememberQuotedMedia(embedded: EmbeddedPost, author: OdinId?, selfOdinId: OdinId?): QuotedMedia? =
    remember(embedded, author, selfOdinId) {
        val payloads = embedded.quotedMedia()
        val fileId = embedded.fileId?.toUuidOrNull()
        val driveId = embedded.channelId?.toUuidOrNull()
        val globalTransitId = embedded.globalTransitId?.toUuidOrNull()
        if (payloads.isEmpty() || author == null || fileId == null || driveId == null || globalTransitId == null) {
            return@remember null
        }
        val thumb = embedded.previewThumbnail?.let { element ->
            runCatching { OdinSystemSerializer.json.decodeFromJsonElement(EmbeddedThumb.serializer(), element) }.getOrNull()
        }
        QuotedMedia(payloads, fileId, driveId, thumb, if (author == selfOdinId) null else feedPeerRef(author, globalTransitId))
    }

@Composable
private fun QuotedArticleCover(source: QuotedMedia, modifier: Modifier) {
    MomentMediaItem(
        payload = source.payloads.first(),
        fileId = source.fileId,
        driveId = source.driveId,
        previewThumbnail = source.thumb,
        keyHeader = KeyHeader.empty(),
        isEncrypted = false,
        modifier = modifier,
        shape = RectangleShape,
        sharedTransitionScope = null,
        animatedVisibilityScope = null,
        messageId = source.fileId,
        peer = source.peer,
    )
}

@Composable
private fun QuotedPostMedia(
    media: QuotedMedia,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    MomentMediaGallery(
        payloads = media.payloads,
        fileId = media.fileId,
        driveId = media.driveId,
        previewThumbnail = media.thumb,
        // Repost is only offered on public (unencrypted) posts, so these payloads carry no per-payload iv.
        keyHeader = KeyHeader.empty(),
        isEncrypted = false,
        modifier = modifier.fillMaxWidth(),
        onMediaClick = onClick?.let { open -> { _: PayloadDescriptor -> open() } },
        sharedTransitionScope = null,
        animatedVisibilityScope = null,
        messageId = media.fileId,
        downloadingFiles = emptySet(),
        minAspect = FeedMinMediaAspect,
        peer = media.peer,
    )
}

// Parse-tolerant by design: a bare URL with no preview payload stays plain text — previews are never fetched
// on the fly in the timeline. Title/domain/description come off the header, so they show even with no image.
@OptIn(ExperimentalEncodingApi::class)
@Composable
private fun PostLinkPreview(
    post: FeedPostItem,
    modifier: Modifier = Modifier,
) {
    val payload = post.payloads.firstOrNull { it.key == FeedProtocol.LinksPayloadKey } ?: return
    val descriptor = remember(payload.descriptorContent) {
        payload.linkPreviews()?.firstOrNull()
    } ?: return

    // Public posts ship the payload plaintext (no per-payload iv); only encrypted posts carry one. This
    // governs the image fetch only — the descriptor text renders either way.
    val keyHeader = remember(payload.iv, post.keyHeader) { payload.keyHeaderIn(post.keyHeader) }

    // Warming contacts the linked site before any tap; a private post's link must not leak that way.
    if (!post.isEncrypted) WarmLinkWhileShown(descriptor.url)
    val source = post.mediaSource()
    LinkPreviewCard(
        descriptor = descriptor,
        fileId = post.fileId,
        driveId = source.driveId,
        payloadKey = payload.key,
        keyHeader = keyHeader,
        previewThumbnail = payload.previewThumbnail?.toEmbeddedThumb(),
        modifier = modifier,
        imageMaxHeight = feedMediaMaxHeight(),
        onOpen = { url -> LinkBrowser.open(url) { OpenUrlFailures.report() } },
        payloadContentType = payload.contentType,
        peer = source.peer,
    )
}

@Composable
private fun PostMedia(
    post: FeedPostItem,
    onMediaClick: (index: Int) -> Unit,
    onDoubleTapLike: () -> Unit,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    shape: Shape,
    cropToCell: Boolean,
    modifier: Modifier = Modifier,
) {
    val mediaPayloads: List<PayloadDescriptor> =
        post.payloads.filter { it.key.startsWith(FeedProtocol.MediaPayloadKeyPrefix) }
    if (mediaPayloads.isEmpty()) return
    val source = post.mediaSource()
    val visual = mediaPayloads.filterNot { it.isFeedFile() }
    val files = mediaPayloads.filter { it.isFeedFile() }

    var burstTick by remember { mutableIntStateOf(0) }

    Column(modifier = modifier) {
        if (visual.isNotEmpty()) {
            Box {
                MomentMediaGallery(
                    payloads = visual,
                    fileId = post.fileId,
                    driveId = source.driveId,
                    previewThumbnail = post.previewThumbnail,
                    keyHeader = post.keyHeader,
                    isEncrypted = post.isEncrypted,
                    modifier = Modifier.fillMaxWidth(),
                    onMediaClick = { payload ->
                        onMediaClick(mediaPayloads.indexOf(payload).coerceAtLeast(0))
                    },
                    onDoubleTap = {
                        burstTick++
                        onDoubleTapLike()
                    },
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                    messageId = post.id,
                    downloadingFiles = emptySet(),
                    minAspect = FeedMinMediaAspect,
                    peer = source.peer,
                    shape = shape,
                    cropToCell = cropToCell,
                )
                DoubleTapHeartBurst(tick = burstTick)
            }
        }
        if (files.isNotEmpty()) {
            FeedFileRows(
                post = post,
                files = files,
                onFileClick = { payload -> onMediaClick(mediaPayloads.indexOf(payload).coerceAtLeast(0)) },
            )
        }
    }
}

// The white tint is deliberately not a theme role — the media beneath it is arbitrary.
@Composable
private fun BoxScope.DoubleTapHeartBurst(tick: Int) {
    if (tick == 0) return
    val scale = remember { Animatable(0.2f) }
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(tick) {
        alpha.snapTo(0.95f)
        scale.snapTo(0.2f)
        scale.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
        )
        alpha.animateTo(0f, tween(durationMillis = 260))
    }
    // Shadow heart for legibility on light media.
    Icon(
        imageVector = Icons.Filled.Favorite,
        contentDescription = null,
        tint = Color.Black.copy(alpha = 0.25f),
        modifier = Modifier
            .align(Alignment.Center)
            .size(110.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                this.alpha = alpha.value
            },
    )
    Icon(
        imageVector = Icons.Filled.Favorite,
        contentDescription = null,
        tint = Color.White,
        modifier = Modifier
            .align(Alignment.Center)
            .size(104.dp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                this.alpha = alpha.value
            },
    )
}
