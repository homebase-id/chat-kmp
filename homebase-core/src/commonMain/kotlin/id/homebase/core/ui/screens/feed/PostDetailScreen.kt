package id.homebase.core.ui.screens.feed

import androidx.compose.runtime.key
import id.homebase.chat.miniapp.FirstSyncScreen
import id.homebase.core.ui.navigation.Route
import id.homebase.core.config.FEED_MINI_APP
import id.homebase.core.ui.screens.privatedrive.AppSetUpPrompt
import id.homebase.core.ui.screens.privatedrive.SignsInAgain
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.VerticalDivider
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.text.style.TextAlign
import id.homebase.api.client.FailureKind
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.common.OdinId
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.core.feed.services.ChannelDefinition
import id.homebase.core.feed.services.ChannelDefinitionService
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import id.homebase.core.feed.services.authorOdinId
import id.homebase.core.feed.services.isAuthoredBy
import id.homebase.core.feed.services.shareAction
import id.homebase.core.util.buildBlockUrl
import id.homebase.core.util.getUriHandler
import id.homebase.core.ui.screens.feed.widget.CommentComposer
import id.homebase.core.ui.screens.feed.widget.CommentsInputHost
import id.homebase.core.ui.screens.feed.widget.CommentDenialNote
import id.homebase.core.ui.screens.feed.widget.CommentSkeletons
import id.homebase.core.ui.screens.feed.widget.CommentsEmptyState
import id.homebase.core.ui.screens.feed.widget.commentDenial
import id.homebase.core.ui.screens.feed.widget.ComposerFocusRequest
import id.homebase.core.ui.screens.feed.widget.commentThreadItems
import id.homebase.core.ui.screens.feed.widget.CommentThreadState
import id.homebase.core.ui.screens.feed.widget.rememberCommentThreadState
import id.homebase.core.ui.screens.feed.widget.threadOf
import id.homebase.core.ui.screens.feed.widget.FeedMediaFullScreenHost
import id.homebase.core.ui.screens.feed.widget.PostCard
import id.homebase.core.ui.screens.feed.widget.PostCardPart
import id.homebase.core.ui.screens.feed.widget.feedMediaOverlay
import id.homebase.core.ui.screens.feed.widget.PostReactionsSheet
import id.homebase.core.ui.screens.feed.widget.rememberShareLink
import id.homebase.core.widget.SnackbarAboveInput
import id.homebase.core.widget.keepSnackbarsAbove
import id.homebase.resources.MR
import id.homebase.resources.feed_comment_action_failed
import id.homebase.resources.feed_needs_set_up_to_comment
import id.homebase.resources.feed_open_link_failed
import id.homebase.resources.feed_post_block
import id.homebase.resources.feed_post_report
import id.homebase.resources.feed_post_detail_delete
import id.homebase.resources.feed_post_detail_more_actions
import id.homebase.resources.feed_post_detail_not_found
import id.homebase.resources.feed_post_detail_not_shared
import id.homebase.resources.feed_post_detail_unreachable
import id.homebase.resources.feed_post_detail_author_down
import id.homebase.resources.feed_post_detail_no_access
import id.homebase.resources.feed_post_detail_load_failed
import id.homebase.resources.feed_post_detail_load_failed_plain
import id.homebase.resources.feed_post_detail_sign_in_again
import id.homebase.resources.feed_post_detail_retry
import id.homebase.resources.feed_post_detail_open_web
import id.homebase.resources.feed_post_detail_title
import id.homebase.resources.menu_back
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
    onOpenQuoted: (Route.PostDetail) -> Unit,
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
    var overlayPost by remember { mutableStateOf<FeedPostItem?>(null) }
    val postListState = rememberLazyListState()
    // Above [FeedMediaFullScreenHost]: it isn't saved, so the swap would lose it.
    val threadState = rememberCommentThreadState()
    val actionFailedMessage = stringResource(MR.string.feed_comment_action_failed)
    val needsSetUpMessage = stringResource(MR.string.feed_needs_set_up_to_comment)
    val composerFocus = remember { ComposerFocusRequest() }
    LaunchedEffect(Unit) { ArticleOpenTrace.step("detail composed") }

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
                // The page already reads "not found" once its post is gone.
                PostDetailEvent.PostGone -> Unit
                PostDetailEvent.NeedsSetUp -> scope.launch { snackbarHostState.showSnackbar(needsSetUpMessage) }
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
    // Feed's reads go on its own sign-in: without one this post and its thread can't load.
    val signIn = rememberSignInAgainLauncher(viewModel.setUp)
    val needsSetUp by viewModel.setUp.needsSetUp.collectAsStateWithLifecycle()
    // Media that failed on Feed's missing sign-in loads again once it has one.
    val feedSignedIn by viewModel.setUp.signedIn.collectAsStateWithLifecycle()
    val setUpFailed by viewModel.setUp.failed.collectAsStateWithLifecycle()

    FeedMediaFullScreenHost(overlay = overlay, filePost = overlayPost, snackbarHostState = snackbarHostState, onDismiss = { overlay = null }) { sharedScope, visibilityScope ->
        Scaffold(
            topBar = {
                var menuOpen by remember { mutableStateOf(false) }
                Column {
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
                    if (needsSetUp) AppSetUpPrompt(FEED_MINI_APP, setUpFailed, signIn, onSetUp = viewModel.setUp::signInAgain)
                }
            },
        ) { innerPadding ->
            SnackbarAboveInput(snackbarHostState, Modifier.padding(innerPadding).consumeWindowInsets(innerPadding)) {
                key(feedSignedIn) {
                    SignsInAgain(viewModel.setUp, signIn) {
                        PostDetailBody(
                            uiState = uiState,
                            needsSetUp = needsSetUp,
                            channels = channels,
                            listState = postListState,
                            threadState = threadState,
                            composerFocus = composerFocus,
                            draft = viewModel.commentDraft,
                            actions = remember(viewModel) { viewModel.actions() },
                            shareLink = rememberShareLink(snackbarHostState),
                            onMediaClick = { mediaPost, index, title ->
                                feedMediaOverlay(post = mediaPost, index = index, title = title)?.let { overlay = it; overlayPost = mediaPost }
                            },
                            articlePage = { article ->
                                ArticleWebContent(post = article, onClosed = onBack)
                            },
                            onOpenQuoted = onOpenQuoted,
                            sharedTransitionScope = sharedScope,
                            animatedVisibilityScope = visibilityScope,
                        )
                    }
                }
            }
        }

        uiState.reactorsSheet?.let { reactors ->
            PostReactionsSheet(
                reactions = reactors,
                isLoading = uiState.isReactorsLoading,
                ownerOdinId = uiState.selfOdinId?.domainName,
                summaryCounts = uiState.reactorsCounts,
                failure = uiState.reactorsFailure,
                onRetry = viewModel::retryReactors,
                displayNames = uiState.displayNames,
                onContactClick = { onAuthorClick(OdinId(it)) },
                onDismiss = viewModel::dismissReactors,
            )
        }
    }
}

@Composable
internal fun PostDetailBody(
    uiState: PostDetailUiState,
    // The Set up prompt shows above instead.
    needsSetUp: Boolean,
    channels: Map<String, ChannelDefinition>,
    listState: LazyListState,
    threadState: CommentThreadState,
    composerFocus: ComposerFocusRequest,
    draft: CommentDraft,
    actions: PostDetailActions,
    onMediaClick: (post: FeedPostItem, index: Int, title: String) -> Unit,
    modifier: Modifier = Modifier,
    // Null shows an article as its card, as the feed does.
    articlePage: (@Composable (FeedPostItem) -> Unit)? = null,
    onPostClick: () -> Unit = {},
    onOpenQuoted: ((Route.PostDetail) -> Unit)? = null,
    inDialog: Boolean = false,
    // The post on one side, its thread and composer on the other; a post with nothing to show beside the thread stays one column.
    sideBySide: Boolean = false,
    // Opened from the comment button: start at the thread once, then report it done.
    openAtThread: Boolean = false,
    onOpenedAtThread: () -> Unit = {},
    shareLink: ((String) -> Unit)? = null,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
) {
    val uriHandler = getUriHandler()
    val thread = remember(uiState.comments) { threadOf(uiState.comments) }
    val post = uiState.post
    // Two independent gates: the post says whether it accepts comments at all, the drive grants say whether
    // THIS viewer may write one.
    val postAllowsComment = post != null &&
        (post.reactAccess == ReactAccess.All || post.reactAccess == ReactAccess.CommentOnly)
    // An article's page carries its own comments.
    val showsArticlePage = post?.type == PostType.Article && articlePage != null
    // Permissive while the verdict resolves: showing the composer and hiding it a beat later reads worse than
    // a denied user seeing it briefly.
    val canComment = !needsSetUp && !showsArticlePage && postAllowsComment && uiState.canReact?.allowsComment != false && !uiState.readFromAuthor
    val commentDenial = commentDenial(post != null, postAllowsComment, uiState.canReact, uiState.readFromAuthor, needsSetUp)
    val displayNameFor: (OdinId?) -> String = uiState::displayNameFor
    val split = sideBySide && post?.splitsFromThread() == true

    val composer: @Composable () -> Unit = {
        if (canComment) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth().keepSnackbarsAbove(),
            ) {
                CommentComposer(
                    // With the composer's own 12dp start and 8dp end, the avatar and the icon glyphs sit on the dialog's 24dp line.
                    modifier = if (inDialog) {
                        Modifier.padding(start = 12.dp, end = 4.dp)
                    } else {
                        Modifier.wrapContentWidth().widthIn(max = FeedContentMaxWidth)
                    },
                    onSend = actions.postComment,
                    replyingToName = uiState.replyingTo
                        ?.let { displayNameFor(it.originalAuthor ?: it.senderOdinId) },
                    replyMention = uiState.replyMention,
                    onCancelReply = actions.cancelReply,
                    focusRequest = composerFocus,
                    selfOdinId = uiState.selfOdinId,
                    selfName = uiState.selfOdinId?.let(displayNameFor),
                    draft = draft,
                )
            }
        }
    }

    CommentsInputHost(modifier.fillMaxSize()) { Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
            when {
                uiState.isLoading -> {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center),
                    )
                }

                post == null && uiState.syncFailure != null -> FirstSyncScreen(uiState.syncFailure, FEED_MINI_APP.label, actions.retryLoad)

                post == null -> PostNotLoaded(
                    failure = uiState.loadFailure,
                    authorName = displayNameFor(uiState.loadFailure?.author),
                    webLink = uiState.webLink,
                    onRetry = actions.retryLoad,
                    onOpenWeb = { link -> uriHandler.openUrl(link) },
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )

                showsArticlePage -> articlePage(post)

                // Full width so the wheel scrolls over the margins too; the content keeps the feed's column.
                else -> BoxWithConstraints {
                    // In the dialog media runs edge to edge and everything else sits on the header's 24dp line.
                    val side = if (inDialog) 0.dp else ((maxWidth - FeedContentMaxWidth) / 2).coerceAtLeast(0.dp)
                    val textInset = if (inDialog) 24.dp else 16.dp
                    // Comment rows carry their own 16dp start; their end buttons, their own glyph padding.
                    val threadInset = textInset - 16.dp
                    if (openAtThread) {
                        val state by rememberUpdatedState(uiState)
                        val density = LocalDensity.current
                        LaunchedEffect(Unit) {
                            snapshotFlow { state.isLoadingComments }.first { !it }
                            // Only if the reader hasn't scrolled while the thread loaded.
                            if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
                                // The action row and divider stay just above the thread.
                                listState.scrollToItem(1, -with(density) { 72.dp.roundToPx() })
                            }
                            if (state.comments.isEmpty() && canComment) composerFocus.request()
                            onOpenedAtThread()
                        }
                    }
                    val postCard: @Composable (PostCardPart) -> Unit = { part ->
                        val authorOdinId = post.originalAuthor ?: post.senderOdinId
                        val isPublicChannel = post.channelId.isBlank() ||
                            post.channelId == FeedProtocol.PublicChannelDriveAlias.toString()
                        val channelName = post.channelId
                            .takeUnless { isPublicChannel }
                            ?.let { channels[it]?.name }
                        PostCard(
                            avatarBeside = false,
                            post = post,
                            displayName = displayNameFor(authorOdinId),
                            channelName = channelName,
                            isPublic = isPublicChannel,
                            onPostClick = onPostClick,
                            onAuthorClick = actions.navigateToAuthor,
                            onMediaClick = { index -> onMediaClick(post, index, displayNameFor(authorOdinId)) },
                            onToggleReaction = actions.togglePostReaction,
                            onOpenComments = {
                                actions.cancelReply()
                                composerFocus.request()
                            },
                            onShowReactors = actions.showReactors,
                            permission = uiState.canReact,
                            sharedTransitionScope = sharedTransitionScope,
                            animatedVisibilityScope = animatedVisibilityScope,
                            displayNames = uiState.displayNames,
                            // Unvalidated wire data — OdinId() throws on a non-domain.
                            embeddedAuthorName = post.embeddedPost?.authorOdinId
                                ?.takeIf { OdinId.isValid(it) }
                                ?.let { displayNameFor(OdinId(it)) },
                            selfOdinId = uiState.selfOdinId,
                            onOpenQuoted = onOpenQuoted,
                            onShare = shareLink?.let { post.shareAction(it) },
                            showCommentPreview = false,
                            textInset = textInset,
                            part = part,
                        )
                    }
                    val threadItems: LazyListScope.() -> Unit = {
                        if (uiState.isLoadingComments) {
                            item(key = "skeleton") { CommentSkeletons(Modifier.padding(horizontal = threadInset)) }
                        } else if (uiState.comments.isEmpty()) {
                            item(key = "empty") { CommentsEmptyState(denial = commentDenial, modifier = Modifier.padding(horizontal = threadInset)) }
                        }
                        // Existing comments always render — reactAccess governs writing, not reading.
                        commentThreadItems(
                            thread = thread,
                            state = threadState,
                            displayNameFor = displayNameFor,
                            isMine = { it.isAuthoredBy(uiState.selfOdinId) },
                            canEditOwn = !uiState.readFromAuthor && !needsSetUp,
                            onToggleCommentReaction = actions.toggleCommentReaction,
                            onReply = { comment ->
                                actions.startReply(comment)
                                composerFocus.request()
                            },
                            onEdit = actions.editComment,
                            onDelete = actions.deleteComment,
                            canReply = canComment,
                            permission = uiState.canReact,
                            inset = threadInset,
                            onBlockAuthor = { author ->
                                uiState.selfOdinId?.let {
                                    uriHandler.openUrl(it.buildBlockUrl(author))
                                }
                            },
                        )
                        if (uiState.comments.isNotEmpty() && commentDenial != null) {
                            item(key = "denial") { CommentDenialNote(commentDenial, Modifier.padding(horizontal = threadInset)) }
                        }
                    }
                    if (split) {
                        Row(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                Column(Modifier.verticalScroll(rememberScrollState())) { postCard(PostCardPart.MediaOnly) }
                            }
                            VerticalDivider()
                            Column(Modifier.width(SplitCommentsPaneWidth).fillMaxHeight()) {
                                LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
                                    item(key = "post") {
                                        postCard(PostCardPart.WithoutMedia)
                                        HorizontalDivider(modifier = Modifier.padding(horizontal = textInset, vertical = 8.dp))
                                    }
                                    threadItems()
                                }
                                composer()
                            }
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(horizontal = side),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            item(key = "post") {
                                postCard(PostCardPart.Whole)

                                HorizontalDivider(modifier = Modifier.padding(horizontal = if (inDialog) textInset else 0.dp, vertical = 8.dp))
                            }
                            threadItems()
                        }
                    }
                }
            }
        }

        if (!split) composer()
    } }
}

internal val SplitCommentsPaneWidth = 400.dp
internal val SplitDialogMaxWidth = 1120.dp

// A text-only post stays one column, as the web client does: media is what the pane beside the thread is for.
internal fun FeedPostItem.splitsFromThread(): Boolean =
    type != PostType.Article && payloads.any { it.key.startsWith(FeedProtocol.MediaPayloadKeyPrefix) }

internal class PostDetailActions(
    val navigateToAuthor: () -> Unit,
    val togglePostReaction: (String) -> Unit,
    val showReactors: () -> Unit,
    val toggleCommentReaction: (PostCommentItem, String) -> Unit,
    val startReply: (PostCommentItem) -> Unit,
    val cancelReply: () -> Unit,
    val editComment: (PostCommentItem, String) -> Unit,
    val deleteComment: (PostCommentItem) -> Unit,
    val postComment: (String, AttachmentInput?) -> Unit,
    val retryLoad: () -> Unit,
)

internal fun PostDetailViewModel.actions() = PostDetailActions(
    navigateToAuthor = ::navigateToAuthor,
    togglePostReaction = ::togglePostReaction,
    showReactors = ::showReactors,
    toggleCommentReaction = ::toggleCommentReaction,
    startReply = ::startReply,
    cancelReply = ::cancelReply,
    editComment = ::editComment,
    deleteComment = ::deleteComment,
    postComment = ::postComment,
    retryLoad = ::retryLoad,
)

@Composable
private fun PostNotLoaded(
    failure: PostLoadFailure?,
    authorName: String,
    webLink: String?,
    onRetry: () -> Unit,
    onOpenWeb: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val author = authorName
    val message = when {
        failure == null -> stringResource(MR.string.feed_post_detail_not_found)
        failure.kind == null -> stringResource(MR.string.feed_post_detail_not_shared, author)
        failure.kind == FailureKind.Network -> stringResource(MR.string.feed_post_detail_unreachable)
        failure.kind == FailureKind.Server -> stringResource(MR.string.feed_post_detail_author_down, author)
        failure.kind == FailureKind.PermissionDenied -> stringResource(MR.string.feed_post_detail_no_access, author)
        failure.kind == FailureKind.SessionExpired || failure.kind == FailureKind.NoDriveKey ->
            stringResource(MR.string.feed_post_detail_sign_in_again)
        failure.reason != null -> stringResource(MR.string.feed_post_detail_load_failed, author, failure.reason)
        else -> stringResource(MR.string.feed_post_detail_load_failed_plain, author)
    }
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (failure?.kind?.clearsUpByItself == true) {
            Button(onClick = onRetry, modifier = Modifier.padding(top = 16.dp)) {
                Text(stringResource(MR.string.feed_post_detail_retry))
            }
        }
        webLink?.let { link ->
            OutlinedButton(onClick = { onOpenWeb(link) }, modifier = Modifier.padding(top = 8.dp)) {
                Text(stringResource(MR.string.feed_post_detail_open_web))
            }
        }
    }
}
