package id.homebase.core.ui.screens.feed

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.core.feed.services.CanReact
import id.homebase.core.feed.services.ChannelDefinitionService
import id.homebase.core.feed.services.DenyReason
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import id.homebase.core.feed.services.authorOdinId
import id.homebase.core.feed.services.isAuthoredBy
import id.homebase.core.util.buildBlockUrl
import id.homebase.core.util.getUriHandler
import id.homebase.core.ui.screens.feed.widget.CommentComposer
import id.homebase.core.ui.screens.feed.widget.ComposerFocusRequest
import id.homebase.core.ui.screens.feed.widget.commentThreadItems
import id.homebase.core.ui.screens.feed.widget.rememberCommentThreadState
import id.homebase.core.ui.screens.feed.widget.threadOf
import id.homebase.core.ui.screens.feed.widget.FeedMediaFullScreenHost
import id.homebase.core.ui.screens.feed.widget.PostCard
import id.homebase.core.ui.screens.feed.widget.feedMediaOverlay
import id.homebase.core.widget.ReactionsBottomSheet
import id.homebase.core.widget.SnackbarAboveInput
import id.homebase.core.widget.keepSnackbarsAbove
import id.homebase.resources.MR
import id.homebase.resources.feed_comment_action_failed
import id.homebase.resources.feed_comment_denied_anonymous
import id.homebase.resources.feed_comment_denied_no_access
import id.homebase.resources.feed_comment_denied_unknown
import id.homebase.resources.feed_open_link_failed
import id.homebase.resources.feed_post_block
import id.homebase.resources.feed_post_detail_comments_disabled
import id.homebase.resources.feed_post_report
import id.homebase.resources.feed_post_detail_delete
import id.homebase.resources.feed_post_detail_more_actions
import id.homebase.resources.feed_post_detail_not_found
import id.homebase.resources.feed_post_detail_title
import id.homebase.resources.menu_back
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel

// A post that disallows comments still shows the ones it has — only the composer goes away.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PostDetailScreen(
    viewModel: PostDetailViewModel = koinViewModel(),
    onBack: () -> Unit,
    onAuthorClick: (OdinId) -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val channelService = koinInject<ChannelDefinitionService>()
    val channels by channelService.channels.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val uriHandler = getUriHandler()
    val openLinkFailedMessage = stringResource(MR.string.feed_open_link_failed)
    var preparedUrl by remember { mutableStateOf<Any?>(null) }
    // Pure view state; null == closed.
    var overlay by remember { mutableStateOf<FullScreenOverlay?>(null) }
    // Hoisted above [FeedMediaFullScreenHost]: opening the viewer swaps this screen out of the composition, so
    // a state remembered inside it would come back scrolled to the top.
    val postListState = rememberLazyListState()
    val threadState = rememberCommentThreadState()
    val thread = remember(uiState.comments) { threadOf(uiState.comments) }
    val actionFailedMessage = stringResource(MR.string.feed_comment_action_failed)
    val composerFocus = remember { ComposerFocusRequest() }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is PostDetailEvent.NavigateBack -> {
                    uriHandler.closePreparedUrl(preparedUrl); preparedUrl = null
                    onBack()
                }
                is PostDetailEvent.NavigateToAuthor -> {
                    uriHandler.closePreparedUrl(preparedUrl); preparedUrl = null
                    onAuthorClick(event.odinId)
                }
                is PostDetailEvent.OpenReport -> {
                    uriHandler.openPreparedUrlInApp(preparedUrl, event.url) { scope.launch { snackbarHostState.showSnackbar(openLinkFailedMessage) } }
                    preparedUrl = null
                }
                is PostDetailEvent.OpenReportFailed -> {
                    uriHandler.closePreparedUrl(preparedUrl); preparedUrl = null
                    scope.launch { snackbarHostState.showSnackbar(openLinkFailedMessage) }
                }
                is PostDetailEvent.ShowSnackbar -> {
                    uriHandler.closePreparedUrl(preparedUrl); preparedUrl = null
                    scope.launch {
                        snackbarHostState.showSnackbar(event.message ?: actionFailedMessage)
                    }
                }
            }
        }
    }

    val post = uiState.post
    // Two independent gates: the post says whether it accepts comments at all, the drive grants say whether
    // THIS viewer may write one.
    val postAllowsComment = post != null &&
        (post.reactAccess == ReactAccess.All || post.reactAccess == ReactAccess.CommentOnly)
    // Permissive while the verdict resolves: showing the composer and hiding it a beat later reads worse than
    // a denied user seeing it briefly.
    val isArticle = post?.type == PostType.Article
    // An article's page carries its own comments.
    val canComment = !isArticle && postAllowsComment && uiState.canReact?.allowsComment != false
    val commentDenial = commentDenial(post != null, postAllowsComment, uiState.canReact)

    val displayNameFor: (OdinId?) -> String = { odinId ->
        odinId?.let { id -> uiState.displayNames[id]?.takeIf { it.isNotBlank() } }
            ?: odinId?.domainName.orEmpty()
    }

    FeedMediaFullScreenHost(overlay = overlay, onDismiss = { overlay = null }) { sharedScope, visibilityScope ->
        Scaffold(
            topBar = {
                var menuOpen by remember { mutableStateOf(false) }
                TopAppBar(
                    title = { Text(stringResource(MR.string.feed_post_detail_title)) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(MR.string.menu_back),
                            )
                        }
                    },
                    actions = {
                        // originalAuthor survives the server stripping senderOdinId.
                        val isMyPost = post?.isAuthoredBy(uiState.selfOdinId) == true
                        val postAuthor = post?.authorOdinId
                        if (post != null) {
                            IconButton(onClick = { menuOpen = true }) {
                                Icon(
                                    imageVector = Icons.Filled.MoreVert,
                                    contentDescription = stringResource(
                                        MR.string.feed_post_detail_more_actions,
                                    ),
                                )
                            }
                            DropdownMenu(
                                expanded = menuOpen,
                                onDismissRequest = { menuOpen = false },
                            ) {
                                if (isMyPost) {
                                    // ponytail: post composer disabled for now — the owner Edit item is gone;
                                    // Delete stays. Restore it + Route.PostCompose to re-enable.
                                    DropdownMenuItem(
                                        text = {
                                            Text(stringResource(MR.string.feed_post_detail_delete))
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Filled.Delete,
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            menuOpen = false
                                            viewModel.deletePost()
                                        },
                                    )
                                } else if (postAuthor != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(MR.string.feed_post_report)) },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Outlined.Flag,
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            menuOpen = false
                                            preparedUrl = uriHandler.prepareOpenUrl()
                                            viewModel.reportPost()
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(MR.string.feed_post_block)) },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Outlined.Block,
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            menuOpen = false
                                            uiState.selfOdinId?.let {
                                                uriHandler.openUrl(it.buildBlockUrl(postAuthor))
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    },
                )
            },
        ) { innerPadding ->
            SnackbarAboveInput(snackbarHostState, Modifier.padding(innerPadding).consumeWindowInsets(innerPadding)) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.weight(1f)) {
                        when {
                            uiState.isLoading -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.align(Alignment.Center),
                                )
                            }

                            post == null -> {
                                Text(
                                    text = stringResource(MR.string.feed_post_detail_not_found),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .padding(24.dp),
                                )
                            }

                            isArticle -> ArticleWebContent(
                                post = post,
                                isSystemDark = isSystemInDarkTheme(),
                                onClosed = onBack,
                            )

                            else -> {
                                LazyColumn(state = postListState, modifier = Modifier.fillMaxSize()) {
                                    item(key = "post") {
                                        val authorOdinId = post.originalAuthor ?: post.senderOdinId
                                        val isPublicChannel = post.channelId.isBlank() ||
                                            post.channelId == FeedProtocol.PublicChannelDriveAlias.toString()
                                        val channelName = post.channelId
                                            .takeUnless { isPublicChannel }
                                            ?.let { channels[it]?.name }
                                        PostCard(
                                            post = post,
                                            displayName = displayNameFor(authorOdinId),
                                            channelName = channelName,
                                            isPublic = isPublicChannel,
                                            onPostClick = {},
                                            onAuthorClick = viewModel::navigateToAuthor,
                                            onMediaClick = { index ->
                                                feedMediaOverlay(
                                                    post = post,
                                                    index = index,
                                                    title = displayNameFor(authorOdinId),
                                                )?.let { overlay = it }
                                            },
                                            onToggleReaction = viewModel::togglePostReaction,
                                            onOpenComments = {
                                                viewModel.cancelReply()
                                                composerFocus.request()
                                            },
                                            onShowReactors = viewModel::showReactors,
                                            permission = uiState.canReact,
                                            sharedTransitionScope = sharedScope,
                                            animatedVisibilityScope = visibilityScope,
                                            displayNames = uiState.displayNames,
                                            // Unvalidated wire data — OdinId() throws on a non-domain.
                                            embeddedAuthorName = post.embeddedPost?.authorOdinId
                                                ?.takeIf { OdinId.isValid(it) }
                                                ?.let { displayNameFor(OdinId(it)) },
                                            selfOdinId = uiState.selfOdinId,
                                            showCommentPreview = false,
                                        )

                                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                                    }
                                    if (uiState.isLoadingComments) {
                                        item(key = "loading") {
                                            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                                LoadingIndicator(modifier = Modifier.padding(16.dp))
                                            }
                                        }
                                    }
                                    // Existing comments always render — reactAccess governs writing, not reading.
                                    commentThreadItems(
                                        thread = thread,
                                        state = threadState,
                                        displayNameFor = displayNameFor,
                                        isMine = { it.isAuthoredBy(uiState.selfOdinId) },
                                        onToggleCommentReaction = viewModel::toggleCommentReaction,
                                        onReply = { comment ->
                                            viewModel.startReply(comment)
                                            composerFocus.request()
                                        },
                                        onEdit = { comment, newBody ->
                                            viewModel.editComment(comment, newBody)
                                        },
                                        onDelete = viewModel::deleteComment,
                                        canReply = canComment,
                                        permission = uiState.canReact,
                                        onBlockAuthor = { author ->
                                            uiState.selfOdinId?.let {
                                                uriHandler.openUrl(it.buildBlockUrl(author))
                                            }
                                        },
                                    )
                                    commentDenial?.let { reason ->
                                        item(key = "denial") {
                                            Text(
                                                text = stringResource(reason),
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(24.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (canComment) {
                        Surface(
                            tonalElevation = 2.dp,
                            modifier = Modifier.fillMaxWidth().keepSnackbarsAbove(),
                        ) {
                            CommentComposer(
                                onSend = { text, attachment ->
                                    viewModel.postComment(text, attachment)
                                },
                                replyingToName = uiState.replyingTo
                                    ?.let { displayNameFor(it.originalAuthor ?: it.senderOdinId) },
                                onCancelReply = viewModel::cancelReply,
                                focusRequest = composerFocus,
                            )
                        }
                    }
                }
            }
        }

        uiState.reactorsSheet?.let { reactors ->
            ReactionsBottomSheet(
                reactions = reactors,
                isLoading = uiState.isReactorsLoading,
                ownerOdinId = uiState.selfOdinId?.domainName,
                summaryCounts = uiState.reactorsCounts,
                onContactClick = { onAuthorClick(OdinId(it)) },
                onDismiss = viewModel::dismissReactors,
            )
        }
    }
}

// Null while the verdict is still resolving — no message beats a message that flips a moment later.
private fun commentDenial(
    hasPost: Boolean,
    postAllowsComment: Boolean,
    canReact: CanReact?,
): StringResource? = when {
    !hasPost -> null
    !postAllowsComment -> MR.string.feed_post_detail_comments_disabled
    canReact == null || canReact.allowsComment -> null
    canReact !is CanReact.Denied -> MR.string.feed_post_detail_comments_disabled
    else -> when (canReact.reason) {
        DenyReason.NotAuthenticated -> MR.string.feed_comment_denied_anonymous
        DenyReason.NotAuthorized -> MR.string.feed_comment_denied_no_access
        DenyReason.DisabledOnPost -> MR.string.feed_post_detail_comments_disabled
        DenyReason.Unknown -> MR.string.feed_comment_denied_unknown
    }
}
