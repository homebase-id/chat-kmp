package id.homebase.core.ui.screens.feed

import androidx.compose.runtime.key
import id.homebase.core.ui.navigation.Route
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import id.homebase.core.feed.services.authorOdinId
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.conversationlist.ExtendPermissionUiState
import id.homebase.chat.widget.ExtendPermissionDialog
import id.homebase.core.config.FEED_MINI_APP
import id.homebase.core.ui.screens.privatedrive.AppSetUpPrompt
import id.homebase.core.ui.screens.privatedrive.rememberSignInAgainLauncher
import id.homebase.core.feed.services.ChannelDefinition
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.shareAction
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.util.buildBlockUrl
import id.homebase.core.util.isExpandedLayout
import id.homebase.core.util.getUriHandler
import id.homebase.core.widget.TouchPullToRefreshBox
import id.homebase.core.ui.screens.feed.widget.CommentsModalSheet
import id.homebase.core.ui.screens.feed.widget.CommentThreadState
import id.homebase.core.ui.screens.feed.widget.CommentsDialog
import id.homebase.core.ui.screens.feed.widget.FEED_SKELETON_COUNT
import id.homebase.core.ui.screens.feed.widget.FeedMediaFullScreenHost
import id.homebase.core.ui.screens.feed.widget.FeedMessageState
import id.homebase.core.ui.screens.feed.widget.PostCard
import id.homebase.core.ui.screens.feed.widget.PostReactionsSheet
import id.homebase.core.ui.screens.feed.widget.PostSkeleton
import id.homebase.core.ui.screens.feed.widget.feedMediaOverlay
import id.homebase.core.ui.screens.feed.widget.rememberShareLink
import id.homebase.resources.MR
import id.homebase.resources.feed_comment_action_failed
import id.homebase.resources.feed_open_link_failed
import id.homebase.resources.feed_timeline_compose_action
import id.homebase.resources.feed_timeline_empty_body
import id.homebase.resources.feed_timeline_empty_title
import id.homebase.resources.feed_timeline_error_body
import id.homebase.resources.feed_timeline_error_retry
import id.homebase.resources.feed_timeline_error_title
import id.homebase.resources.feed_timeline_find_people
import id.homebase.resources.feed_timeline_following_action
import id.homebase.resources.feed_timeline_title
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.uuid.Uuid

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedTimelineScreen(
    viewModel: FeedTimelineViewModel = koinViewModel(),
    onNavigateToDetail: (Uuid) -> Unit,
    onNavigateToFollowing: () -> Unit,
    onNavigateToComposer: () -> Unit,
    onRepost: (FeedPostItem) -> Unit,
    onAuthorClick: (OdinId) -> Unit,
    onOpenQuoted: (Route.PostDetail) -> Unit,
    scrollToTop: Boolean = false,
    onScrollToTopHandled: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = getUriHandler()
    val openLinkFailedMessage = stringResource(MR.string.feed_open_link_failed)
    val channels by viewModel.channels.collectAsStateWithLifecycle()
    val displayNames by viewModel.displayNames.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val shareLink = rememberShareLink(snackbarHostState)
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(
        state = rememberTopAppBarState(),
    )
    val scope = rememberCoroutineScope()
    // null == comments sheet closed.
    var commentsPostId by remember { mutableStateOf<Uuid?>(null) }
    // Set by the comment button, cleared once the dialog has scrolled to the thread.
    var commentsAtThread by remember { mutableStateOf(false) }
    // Kept past dismissal: posting a comment is fire-and-forget on a VM that outlives the sheet, so a rejection
    // can land with the sheet already gone and its own collector dead.
    var lastCommentsPostId by remember { mutableStateOf<Uuid?>(null) }
    val commentsListState = remember(commentsPostId) { LazyListState() }
    val commentsThreadState = remember(commentsPostId) { CommentThreadState() }
    // Pre-opened popup for the report flow: opened synchronously in the click handler so Safari's
    // popup blocker accepts it, navigated once the ViewModel resolves the reporting URL.
    var preparedUrl by remember { mutableStateOf<Any?>(null) }
    // Pure view state, so it lives here rather than in the VM; null == closed.
    var overlay by remember { mutableStateOf<FullScreenOverlay?>(null) }
    var overlayPost by remember { mutableStateOf<FeedPostItem?>(null) }
    // Above [FeedMediaFullScreenHost]: the scroll-to-top effect, outside it, drives the list.
    val listState = rememberLazyListState()
    WarmArticlePage(uiState.posts, listState)

    LaunchedEffect(scrollToTop) {
        if (scrollToTop) {
            listState.animateScrollToItem(0)
            onScrollToTopHandled()
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is FeedTimelineEvent.NavigateToDetail -> {
                    uriHandler.closePreparedUrl(preparedUrl); preparedUrl = null
                    onNavigateToDetail(event.postId)
                }
                is FeedTimelineEvent.OpenReport -> {
                    uriHandler.openPreparedUrlInApp(preparedUrl, event.url) { scope.launch { snackbarHostState.showSnackbar(openLinkFailedMessage) } }
                    preparedUrl = null
                }
                is FeedTimelineEvent.ShowSnackbar -> {
                    uriHandler.closePreparedUrl(preparedUrl); preparedUrl = null
                    snackbarHostState.showSnackbar(TranslationUtil.getString(event.messageKey))
                }
            }
        }
    }

    // Permission-drift check on every screen entry: the feed-qualified VM checks once on construction and caches
    // that verdict, so a grant added or revoked later would never resurface the dialog.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.feedPermissionViewModel.recheckPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    ExtendPermissionDialog(viewModel = viewModel.feedPermissionViewModel)
    val signIn = rememberSignInAgainLauncher(viewModel.setUp)
    val needsSetUp by viewModel.setUp.needsSetUp.collectAsStateWithLifecycle()
    // Media that failed on Feed's missing sign-in loads again once it has one.
    val feedSignedIn by viewModel.setUp.signedIn.collectAsStateWithLifecycle()
    val setUpFailed by viewModel.setUp.failed.collectAsStateWithLifecycle()
    val chatsDialog by viewModel.feedPermissionViewModel.uiState.collectAsStateWithLifecycle()
    // One owner-console trip at a time: Feed's own asks once Chat's is answered.
    if (!needsSetUp && chatsDialog !is ExtendPermissionUiState.ShowDialog) {
        ExtendPermissionDialog(viewModel = viewModel.feedAppPermissionViewModel)
    }

    // Above the media host, which drops its content while a photo is open: the collector and the dialog's state
    // must outlive that, and a rejection can land after the sheet is gone.
    val commentsViewModel: PostDetailViewModel? = lastCommentsPostId?.let { pid ->
        koinViewModel(key = "feed-comments-$pid") { parametersOf(pid) }
    }
    // Keeps the thread live behind the photo viewer; closed comments let it stop, so a reopen refreshes.
    if (commentsPostId != null) commentsViewModel?.uiState?.collectAsStateWithLifecycle()
    // The dialog's, held here so an error raised while a photo hides the dialog shows when it returns.
    val commentsSnackbar = remember(lastCommentsPostId) { SnackbarHostState() }
    val commentFailedMessage = stringResource(MR.string.feed_comment_action_failed)
    LaunchedEffect(commentsViewModel) {
        commentsViewModel?.events?.collect { event ->
            // While the sheet or dialog is up it hosts its own snackbar; otherwise the Scaffold's is the only one.
            // Shown from a separate scope so a lingering snackbar can't stall the collector.
            if (event is PostDetailEvent.PostGone) commentsPostId = null
            if (event is PostDetailEvent.ShowSnackbar && (commentsPostId == null || overlay != null)) {
                val host = if (commentsPostId == null) snackbarHostState else commentsSnackbar
                scope.launch { host.showSnackbar(event.message ?: commentFailedMessage) }
            }
        }
    }

    FeedMediaFullScreenHost(overlay = overlay, filePost = overlayPost, snackbarHostState = snackbarHostState, onDismiss = { overlay = null }) { sharedScope, visibilityScope ->
        Scaffold(
            modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            topBar = {
                Column {
                    TopAppBar(
                        title = { Text(stringResource(MR.string.feed_timeline_title)) },
                        actions = {
                            // Labelled: the Group icon alone reads as groups or contacts, not who you follow
                            TextButton(onClick = onNavigateToFollowing) {
                                Icon(
                                    imageVector = Icons.Outlined.Group,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(MR.string.feed_timeline_following_action))
                            }
                        },
                        scrollBehavior = scrollBehavior,
                    )
                    if (needsSetUp) AppSetUpPrompt(listOf(FEED_MINI_APP), setUpFailed, signIn, onSetUp = viewModel.setUp::signInAgain)
                }
            },
            floatingActionButton = {
                // A post written before Set up would sit held on Feed's missing sign-in.
                if (!needsSetUp) {
                    ExtendedFloatingActionButton(
                        onClick = onNavigateToComposer,
                        icon = { Icon(imageVector = Icons.Rounded.Edit, contentDescription = null) },
                        text = { Text(stringResource(MR.string.feed_timeline_compose_action)) },
                    )
                }
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { innerPadding ->
            val contentModifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding)

            val body = when {
                // Gated on an empty list: a refresh that fails over a populated feed reports on the snackbar.
                uiState.errorMessage != null && uiState.posts.isEmpty() -> FeedBody.Error
                uiState.isLoading && uiState.posts.isEmpty() -> FeedBody.Loading
                uiState.posts.isEmpty() -> FeedBody.Empty
                else -> FeedBody.Posts
            }
            val fade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
            val wide = isExpandedLayout()
            val channelNames = remember(channels) { channels.values.map { it.name }.sorted() }
            FeedColumns(
                wide = wide,
                modifier = contentModifier.then(
                    if (wide) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier,
                ),
                suggestions = {
                    FeedSuggestionsPane(
                        channelNames = channelNames,
                        onPersonClick = onAuthorClick,
                        onSeeAll = onNavigateToFollowing,
                        snackbarHostState = snackbarHostState,
                    )
                },
            ) {
            AnimatedContent(
                targetState = body,
                transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) },
            ) { shown ->
                when (shown) {
                    FeedBody.Error -> FeedMessageState(
                        icon = Icons.Outlined.CloudOff,
                        iconContentDescription = null,
                        title = stringResource(MR.string.feed_timeline_error_title),
                        body = stringResource(MR.string.feed_timeline_error_body),
                        actionLabel = stringResource(MR.string.feed_timeline_error_retry),
                        onAction = viewModel::refresh,
                        modifier = Modifier.fillMaxSize(),
                    )

                    FeedBody.Loading -> FeedTimelineLoading(wide = wide, modifier = Modifier.fillMaxSize())

                    FeedBody.Empty -> FeedMessageState(
                        icon = Icons.Outlined.DynamicFeed,
                        iconContentDescription = null,
                        title = stringResource(MR.string.feed_timeline_empty_title),
                        body = stringResource(MR.string.feed_timeline_empty_body),
                        modifier = Modifier.fillMaxSize(),
                        // The Following screen opens on Suggested when you follow no one yet
                        actionLabel = stringResource(MR.string.feed_timeline_find_people),
                        onAction = onNavigateToFollowing,
                    )

                    FeedBody.Posts -> key(feedSignedIn) {
                        FeedTimelineList(
                            uiState = uiState,
                            wide = wide,
                            listState = listState,
                            onRefresh = viewModel::refresh,
                            onLoadMore = viewModel::loadMore,
                            onPostClick = { ArticleOpenTrace.tap(); viewModel.onPostClick(it) },
                            onOpenComments = { id, atThread ->
                                commentsPostId = id
                                lastCommentsPostId = id
                                commentsAtThread = atThread
                            },
                            onOpenMedia = { post, index, title ->
                                feedMediaOverlay(post, index, title)?.let { overlay = it; overlayPost = post }
                            },
                            onShowReactors = viewModel::showReactors,
                            onToggleReaction = viewModel::onToggleReaction,
                            onRepost = onRepost,
                            shareLink = shareLink,
                            onAuthorClick = onAuthorClick,
                            onOpenQuoted = onOpenQuoted,
                            onDeletePost = viewModel::deletePost,
                            onReportPost = { post ->
                                preparedUrl = uriHandler.prepareOpenUrl()
                                viewModel.reportPost(post)
                            },
                            onBlockAuthor = { author ->
                                uiState.selfOdinId?.let { uriHandler.openUrl(it.buildBlockUrl(author)) }
                            },
                            selfOdinId = uiState.selfOdinId,
                            channels = channels,
                            channelNameFor = viewModel::channelNameFor,
                            isPublicChannel = viewModel::isPublicChannel,
                            sharedTransitionScope = sharedScope,
                            animatedVisibilityScope = visibilityScope,
                            displayNames = displayNames,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
            }
        }

        val pid = lastCommentsPostId
        // Hidden, not dismissed, while a photo from it is open: its window would sit over the viewer.
        if (pid != null && commentsViewModel != null && commentsPostId != null && overlay == null) {
            if (isExpandedLayout()) {
                CommentsDialog(
                    viewModel = commentsViewModel,
                    channels = channels,
                    listState = commentsListState,
                    threadState = commentsThreadState,
                    snackbarHostState = commentsSnackbar,
                    onDismiss = { commentsPostId = null },
                    onAuthorClick = onAuthorClick,
                    onMediaClick = { post, index, title -> feedMediaOverlay(post, index, title)?.let { overlay = it; overlayPost = post } },
                    onOpenArticle = {
                        commentsPostId = null
                        viewModel.onPostClick(pid)
                    },
                    onOpenQuoted = { route ->
                        commentsPostId = null
                        onOpenQuoted(route)
                    },
                    openAtThread = commentsAtThread,
                    onOpenedAtThread = { commentsAtThread = false },
                )
            } else {
                CommentsModalSheet(
                    postId = pid,
                    onDismiss = { commentsPostId = null },
                    onAuthorClick = onAuthorClick,
                    viewModel = commentsViewModel,
                )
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
                displayNames = displayNames,
                onContactClick = { onAuthorClick(OdinId(it)) },
                onDismiss = viewModel::dismissReactors,
            )
        }
    }
}

private const val LOAD_MORE_THRESHOLD = 4

// ponytail: on wide windows the feed column is capped to 80% width and centered; phone-width (< 600dp) stays
// full width. Bump FEED_WIDE_FRACTION down (or swap for a widthIn max) if 80% still reads too wide.
private val FEED_WIDE_BREAKPOINT = 600.dp
private const val FEED_WIDE_FRACTION = 0.8f

// Shared by the real list and the loading skeletons so both track the same column width.
@Composable
private fun FeedWidthContainer(
    wide: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        val fraction = if (!wide && maxWidth >= FEED_WIDE_BREAKPOINT) FEED_WIDE_FRACTION else 1f
        content(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction)
                .align(Alignment.TopCenter),
        )
    }
}

@Composable
internal fun FeedTimelineList(
    uiState: FeedTimelineUiState,
    wide: Boolean,
    listState: LazyListState,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onPostClick: (Uuid) -> Unit,
    onOpenComments: (Uuid, atThread: Boolean) -> Unit,
    onOpenMedia: (post: FeedPostItem, index: Int, title: String) -> Unit,
    onShowReactors: (FeedPostItem) -> Unit,
    onToggleReaction: (post: FeedPostItem, emoji: String) -> Unit,
    onRepost: (FeedPostItem) -> Unit,
    shareLink: ((String) -> Unit)? = null,
    onAuthorClick: (OdinId) -> Unit,
    onOpenQuoted: (Route.PostDetail) -> Unit,
    onDeletePost: (FeedPostItem) -> Unit,
    onReportPost: (FeedPostItem) -> Unit,
    onBlockAuthor: (OdinId) -> Unit,
    selfOdinId: OdinId?,
    channels: Map<String, ChannelDefinition>,
    channelNameFor: (String) -> String?,
    isPublicChannel: (String) -> Boolean,
    displayNames: Map<OdinId, String>,
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
    modifier: Modifier = Modifier,
) {
    // The snapshotFlow body returns a coarse Boolean "near the end" key, which snapshotFlow already self-dedups
    // — so no trailing distinctUntilChanged.
    LaunchedEffect(listState, uiState.endReached, uiState.posts.size) {
        if (uiState.endReached) return@LaunchedEffect
        snapshotFlowShouldLoadMore(listState, uiState.posts.size)
            .collect { shouldLoad -> if (shouldLoad) onLoadMore() }
    }

    TouchPullToRefreshBox(
        isRefreshing = uiState.isRefreshing,
        onRefresh = onRefresh,
        modifier = modifier,
    ) {
      FeedWidthContainer(wide) { columnModifier ->
        LazyColumn(
            state = listState,
            modifier = columnModifier,
            contentPadding = feedListPadding(wide),
            verticalArrangement = Arrangement.spacedBy(feedPostGap(wide)),
        ) {
            items(uiState.posts, key = { it.id.toString() }) { post ->
                val author = post.originalAuthor ?: post.senderOdinId
                // The full PostDetail screen is reserved for long-form Articles; a tweet/media post stays inline.
                val isArticle = post.type == PostType.Article
                // originalAuthor survives the server stripping senderOdinId, so it's the reliable own-vs-other signal.
                val isOwnPost = selfOdinId != null && author == selfOdinId
                val displayName = author
                    ?.let { displayNames[it]?.takeIf { n -> n.isNotBlank() } ?: it.domainName }
                    .orEmpty()
                PostCard(
                    // No slide: Compose on iOS misplaces rows scrolling into view. No fade-out: unslid, it overlaps the next row.
                    modifier = Modifier.animateItem(placementSpec = null, fadeOutSpec = null).feedPostCard(wide),
                    post = post,
                    displayName = displayName,
                    channelName = remember(channels, post.channelId) { channelNameFor(post.channelId) },
                    isPublic = isPublicChannel(post.channelId),
                    onToggleReaction = { emoji -> onToggleReaction(post, emoji) },
                    onRepost = if (!post.isEncrypted) ({ onRepost(post) }) else null,
                    onShare = shareLink?.let { post.shareAction(it) },
                    onOpenComments = { onOpenComments(post.id, true) },
                    onShowReactors = { onShowReactors(post) },
                    onPostClick = { if (isArticle) onPostClick(post.id) else onOpenComments(post.id, false) },
                    onMediaClick = { index ->
                        if (isArticle) onPostClick(post.id)
                        else onOpenMedia(post, index, displayName)
                    },
                    onAuthorClick = { if (author != null) onAuthorClick(author) },
                    displayNames = displayNames,
                    // OdinId's constructor throws on a non-domain and the embed's author is unvalidated wire data.
                    embeddedAuthorName = post.embeddedPost?.authorOdinId
                        ?.takeIf { OdinId.isValid(it) }
                        ?.let { displayNames[OdinId(it)]?.takeIf { n -> n.isNotBlank() } },
                    onOpenQuoted = onOpenQuoted,
                    isOwnPost = isOwnPost,
                    selfOdinId = selfOdinId,
                    onEditPost = null,
                    onDeletePost = { onDeletePost(post) },
                    onReportPost = { onReportPost(post) },
                    onBlockAuthor = author?.let { { onBlockAuthor(it) } },
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                )
            }
            if (uiState.isLoadingMore) {
                item(key = LOADING_MORE_KEY) {
                    Box(
                        modifier = Modifier.animateItem(placementSpec = null, fadeOutSpec = null).fillMaxWidth().padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) { LoadingIndicator() }
                }
            }
        }
      }
    }
}

private fun snapshotFlowShouldLoadMore(
    listState: LazyListState,
    itemCount: Int,
) = snapshotFlow {
    val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
    itemCount > 0 && lastVisible >= itemCount - 1 - LOAD_MORE_THRESHOLD
}

@Composable
private fun FeedTimelineLoading(wide: Boolean, modifier: Modifier = Modifier) {
    FeedWidthContainer(wide, modifier) { columnModifier ->
        LazyColumn(
            modifier = columnModifier,
            contentPadding = feedListPadding(wide),
            verticalArrangement = Arrangement.spacedBy(feedPostGap(wide)),
            userScrollEnabled = false,
        ) {
            items(FEED_SKELETON_COUNT) {
                PostSkeleton(Modifier.feedPostCard(wide))
            }
        }
    }
}

private enum class FeedBody { Error, Loading, Empty, Posts }

private const val LOADING_MORE_KEY = "loading-more"
