package id.homebase.core.ui.screens.feed.widget

import androidx.compose.ui.draw.clip
import id.homebase.api.client.payload.PeerFileRef
import id.homebase.chat.services.builder.linkPreviews
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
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
import id.homebase.core.feed.services.CanReact
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.authorOdinId
import id.homebase.core.feed.services.mediaSource
import id.homebase.core.feed.services.toPostAudience
import id.homebase.core.feed.services.previewBody
import id.homebase.core.ui.screens.moments.widget.MaxFeedMediaAspect
import id.homebase.core.ui.screens.moments.widget.MomentMediaItem
import id.homebase.core.ui.screens.moments.widget.MomentMediaGallery
import id.homebase.core.ui.screens.moments.widget.feedMediaMaxHeight
import id.homebase.core.util.formatTimestamp
import id.homebase.core.util.LinkBrowser
import id.homebase.core.util.OpenUrlFailures
import id.homebase.core.util.WarmLinkWhileShown
import id.homebase.core.util.getUriHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import id.homebase.core.feed.services.EmbeddedPost
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import id.homebase.api.client.drives.files.ReactionSummary
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.uuid.Uuid
import kotlin.time.Instant
import id.homebase.resources.MR
import id.homebase.resources.feed_comment_encrypted
import id.homebase.resources.feed_open_article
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
    // The avatar's from the start edge, and everything's from the end edge.
    textInset: Dp = 16.dp,
    part: PostCardPart = PostCardPart.Whole,
    // X's list layout: the avatar in a column of its own and everything else to its right, so the avatars down the
    // left mark where each post begins. An opened post keeps the avatar in its header and the text full width.
    avatarBeside: Boolean = true,
) {
    val showsMedia = part != PostCardPart.WithoutMedia
    if (part == PostCardPart.MediaOnly) {
        PostMedia(
            post = post,
            onMediaClick = onMediaClick,
            onDoubleTapLike = { if (FeedHeart !in post.ownReactions) onToggleReaction(FeedHeart) },
            sharedTransitionScope = sharedTransitionScope,
            animatedVisibilityScope = animatedVisibilityScope,
            modifier = modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface),
        )
        return
    }
    val authorOdinId = post.authorOdinId
    val beside = avatarBeside && authorOdinId != null
    val gap = if (beside) 12.dp else textInset
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = if (beside) textInset else 0.dp, bottom = 4.dp),
    ) {
        if (beside && authorOdinId != null) {
            IdentityAvatar(
                odinId = authorOdinId,
                displayName = displayName,
                options = AvatarOptions(size = 40.dp, onClick = onAuthorClick),
                modifier = Modifier.padding(top = 10.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            if (authorOdinId != null) {
                PostAuthorHeader(
                    authorOdinId = authorOdinId,
                    displayName = displayName,
                    channelName = channelName,
                    // userDate (the author's post time), not createdMs — createdMs is the local aggregation time
                    // for followed posts and renders wrong dates. createdMs still drives the timeline sort.
                    timestampMs = post.userDateMs,
                    onAuthorClick = onAuthorClick,
                    // Leaves the overflow button's own 12dp, so its glyph (when it has one) sits on the text line.
                    modifier = Modifier.padding(start = gap, end = textInset - 12.dp, top = 8.dp),
                    isPublic = isPublic,
                    isOwnPost = isOwnPost,
                    // Only the author sees the audience: on someone else's post the ACL we hold is just our copy's.
                    audience = post.acl.toPostAudience().takeIf { isOwnPost },
                    onEditPost = onEditPost,
                    onDeletePost = onDeletePost,
                    onReportPost = onReportPost,
                    onBlockAuthor = onBlockAuthor,
                    showAvatar = !beside,
                )
            }

            if (post.type == PostType.Article) {
                ArticleCardBody(
                    post = post,
                    onClick = onPostClick,
                    textInset = if (beside) 0.dp else textInset,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                        .then(if (beside) Modifier.padding(start = gap, end = textInset) else Modifier),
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
                        modifier = Modifier.padding(start = gap, end = textInset, top = 4.dp, bottom = 8.dp),
                    )
                }

                post.embeddedPost?.let { embedded ->
                    QuotedPost(
                        embedded = embedded,
                        authorName = embeddedAuthorName,
                        selfOdinId = selfOdinId,
                        modifier = Modifier.padding(start = gap, end = textInset, top = 4.dp, bottom = 4.dp),
                    )
                }

                // Mutually exclusive with media: the sender saves one or the other.
                PostLinkPreview(
                    post = post,
                    modifier = Modifier.padding(start = gap, end = textInset, top = 4.dp, bottom = 4.dp),
                )

                if (showsMedia) {
                    PostMedia(
                        post = post,
                        onMediaClick = onMediaClick,
                        onDoubleTapLike = { if (FeedHeart !in post.ownReactions) onToggleReaction(FeedHeart) },
                        sharedTransitionScope = sharedTransitionScope,
                        animatedVisibilityScope = animatedVisibilityScope,
                        modifier = if (beside) {
                            Modifier.fillMaxWidth().padding(start = gap, end = textInset, top = 4.dp).clip(MaterialTheme.shapes.medium)
                        } else {
                            Modifier.fillMaxWidth().padding(top = 4.dp)
                        },
                    )
                }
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
                modifier = Modifier.padding(start = gap - 8.dp, end = textInset - 8.dp, top = 2.dp, bottom = 2.dp),
            )

            if (showCommentPreview) {
                PostCommentPreview(
                    summary = post.reactionPreview,
                    displayNames = displayNames,
                    onViewAll = onOpenComments,
                    modifier = Modifier.padding(start = gap, end = textInset, bottom = 6.dp),
                )
            }
        }
    }
}

internal const val ArticleHeaderTag = "articleHeader"

@Composable
private fun ArticleCardBody(
    post: FeedPostItem,
    onClick: () -> Unit,
    textInset: Dp,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clickable(onClickLabel = stringResource(MR.string.feed_open_article), role = Role.Button, onClick = onClick)
            .padding(bottom = 8.dp),
    ) {
        post.articleHeader?.let { header ->
            val source = post.mediaSource()
            MomentMediaItem(
                payload = header,
                fileId = post.fileId,
                driveId = source.driveId,
                previewThumbnail = post.previewThumbnail,
                keyHeader = post.keyHeader,
                isEncrypted = post.isEncrypted,
                // Decorative: the card's own label already says it opens the article.
                modifier = Modifier.fillMaxWidth().aspectRatio(2f).clearAndSetSemantics { testTag = ArticleHeaderTag },
                shape = RectangleShape,
                sharedTransitionScope = null,
                animatedVisibilityScope = null,
                messageId = post.id,
                peer = source.peer,
            )
            Spacer(Modifier.height(8.dp))
        }
        if (post.caption.isNotBlank()) {
            Text(
                text = post.caption,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = textInset),
            )
        }
        post.articleSummary?.let { summary ->
            ArticleSummary(
                summary = summary,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(start = textInset, end = textInset, top = 4.dp),
            )
        }
    }
}

// Read straight from the header's ReactionSummary.comments — server-supplied, no per-post fetch.
@Composable
private fun PostCommentPreview(
    summary: ReactionSummary?,
    displayNames: Map<OdinId, String>,
    onViewAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val encryptedLabel = stringResource(MR.string.feed_comment_encrypted)
    // Drop media-only / unparseable rows rather than show an empty line.
    val shown = summary?.comments.orEmpty()
        .map { comment ->
            val name = comment.odinId.takeIf { OdinId.isValid(it) }
                ?.let { displayNames[OdinId(it)]?.takeIf { n -> n.isNotBlank() } }
            (name ?: comment.odinId) to if (comment.isEncrypted) encryptedLabel else comment.previewBody()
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
    val mediaPayloads = remember(embedded.type, embedded.payloads, embedded.primaryMediaFile) { embedded.quotedMedia() }
    val hasText = caption.isNotEmpty() || summary != null
    if (author == null && !hasText && mediaPayloads.isEmpty()) return

    val uriHandler = getUriHandler()
    val permalink = embedded.permalink?.takeIf { it.startsWith("http", ignoreCase = true) }
    val openSource = permalink?.let { link -> { uriHandler.openUrl(link) } }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = if (openSource != null) Modifier.clickable(onClick = openSource) else Modifier,
        ) {
            val captionBelowCover = isArticle && author != null && mediaPayloads.isNotEmpty()
            if (author != null || (hasText && !captionBelowCover)) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    if (author != null) {
                        val name = authorName?.takeIf { it.isNotBlank() } ?: author.domainName
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IdentityAvatar(
                                odinId = author,
                                displayName = name,
                                options = AvatarOptions(size = 28.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = name,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            embedded.userDate?.takeIf { it > 0L }?.let { ms ->
                                VerticalDivider(
                                    modifier = Modifier
                                        .padding(horizontal = 8.dp)
                                        .height(12.dp),
                                    thickness = 1.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                                Text(
                                    text = formatTimestamp(Instant.fromEpochMilliseconds(ms)),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    if (!captionBelowCover) {
                        if (caption.isNotEmpty()) {
                            Text(
                                text = caption,
                                style = if (isArticle) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                                color = if (isArticle) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = if (author != null) 6.dp else 0.dp),
                            )
                        }
                        summary?.let { QuotedArticleSummary(it) }
                    }
                }
            }
            QuotedPostMedia(
                embedded = embedded,
                payloads = mediaPayloads,
                author = author,
                selfOdinId = selfOdinId,
                onClick = openSource,
                asArticleCover = isArticle,
            )
            if (captionBelowCover && hasText) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    if (caption.isNotEmpty()) {
                        Text(
                            text = caption,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    summary?.let { QuotedArticleSummary(it) }
                }
            }
        }
    }
}

// An article's payloads are every image inside it; the card shows only the cover, or none.
internal fun EmbeddedPost.quotedMedia(): List<PayloadDescriptor> {
    if (type != PostType.Article) return payloads.orEmpty().filter { it.key.startsWith(FeedProtocol.MediaPayloadKeyPrefix) && !it.isFeedFile() }
    // Web looks the cover up by key alone; Journal's cover key needn't carry the media prefix.
    val coverKey = primaryMediaFile?.fileKey ?: return emptyList()
    return listOfNotNull(payloads?.firstOrNull { it.key == coverKey && it.isImage() })
}

@Composable
private fun ArticleSummary(summary: String, style: TextStyle, modifier: Modifier = Modifier) {
    Text(
        text = summary,
        style = style,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
private fun QuotedArticleSummary(summary: String) =
    ArticleSummary(summary, MaterialTheme.typography.bodyMedium, Modifier.padding(top = 4.dp))

// The quoted post's bytes live on the SOURCE author's drive — a third identity — so this reads over peer by
// the embed's globalTransitId. Older/trimmed embeds carry no payload list at all.
@Composable
private fun QuotedPostMedia(
    embedded: EmbeddedPost,
    payloads: List<PayloadDescriptor>,
    author: OdinId?,
    selfOdinId: OdinId? = null,
    onClick: (() -> Unit)?,
    asArticleCover: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (payloads.isEmpty() || author == null) return
    val fileId = remember(embedded.fileId) {
        embedded.fileId?.let { runCatching { Uuid.parse(it) }.getOrNull() }
    } ?: return
    val driveId = remember(embedded.channelId) {
        embedded.channelId?.let { runCatching { Uuid.parse(it) }.getOrNull() }
    } ?: return
    val globalTransitId = remember(embedded.globalTransitId) {
        embedded.globalTransitId?.let { runCatching { Uuid.parse(it) }.getOrNull() }
    } ?: return
    val thumb = remember(embedded.previewThumbnail) {
        embedded.previewThumbnail?.let { element ->
            runCatching {
                OdinSystemSerializer.json.decodeFromJsonElement(EmbeddedThumb.serializer(), element)
            }.getOrNull()
        }
    }

    val peer = if (author == selfOdinId) null else PeerFileRef(author, globalTransitId)
    if (asArticleCover) {
        MomentMediaItem(
            payload = payloads.first(),
            fileId = fileId,
            driveId = driveId,
            previewThumbnail = thumb,
            keyHeader = KeyHeader.empty(),
            isEncrypted = false,
            modifier = modifier.fillMaxWidth().aspectRatio(2f).clearAndSetSemantics { testTag = ArticleHeaderTag },
            shape = RectangleShape,
            sharedTransitionScope = null,
            animatedVisibilityScope = null,
            messageId = fileId,
            peer = peer,
        )
        return
    }

    MomentMediaGallery(
        payloads = payloads,
        fileId = fileId,
        driveId = driveId,
        previewThumbnail = thumb,
        // Repost is only offered on public (unencrypted) posts, so these payloads carry no per-payload iv.
        keyHeader = KeyHeader.empty(),
        isEncrypted = false,
        modifier = modifier.fillMaxWidth(),
        onMediaClick = onClick?.let { open -> { _: PayloadDescriptor -> open() } },
        sharedTransitionScope = null,
        animatedVisibilityScope = null,
        messageId = fileId,
        downloadingFiles = emptySet(),
        minAspect = FeedMinMediaAspect,
        peer = peer,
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
    LinkPreviewCard(
        descriptor = descriptor,
        fileId = post.fileId,
        driveId = post.driveId,
        payloadKey = payload.key,
        keyHeader = keyHeader,
        previewThumbnail = payload.previewThumbnail?.toEmbeddedThumb(),
        modifier = modifier,
        imageMaxHeight = feedMediaMaxHeight(),
        onOpen = { url -> LinkBrowser.open(url) { OpenUrlFailures.report() } },
    )
}

@Composable
private fun PostMedia(
    post: FeedPostItem,
    onMediaClick: (index: Int) -> Unit,
    onDoubleTapLike: () -> Unit,
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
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
