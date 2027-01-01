package id.homebase.core.ui.screens.feed.widget

import id.homebase.core.contacts.rememberBlockUser
import id.homebase.core.ui.navigation.Route
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.common.OdinId
import id.homebase.core.feed.services.ChannelDefinition
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.authorOdinId
import id.homebase.core.ui.screens.feed.PostDetailBody
import id.homebase.core.ui.screens.feed.SplitDialogMaxWidth
import id.homebase.core.ui.screens.feed.splitsFromThread
import id.homebase.core.util.isExpandedLayout
import id.homebase.core.ui.screens.feed.PostDetailEvent
import id.homebase.core.ui.screens.feed.displayNameFor
import id.homebase.core.ui.screens.feed.PostDetailViewModel
import id.homebase.core.ui.screens.feed.actions
import id.homebase.core.widget.SnackbarAboveInput
import id.homebase.core.widget.WithTooltip
import id.homebase.resources.MR
import id.homebase.resources.close
import id.homebase.resources.feed_comment_action_failed
import id.homebase.resources.feed_comments_dialog_title
import id.homebase.resources.feed_comments_title
import id.homebase.resources.feed_needs_set_up_to_comment
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel

// The wide feed's comments: the post itself above its thread, so it's never unclear which post they belong to.
@Composable
internal fun CommentsDialog(
    viewModel: PostDetailViewModel,
    channels: Map<String, ChannelDefinition>,
    listState: LazyListState,
    threadState: CommentThreadState,
    snackbarHostState: SnackbarHostState,
    onDismiss: () -> Unit,
    onAuthorClick: (OdinId) -> Unit,
    onMediaClick: (post: FeedPostItem, index: Int, title: String) -> Unit,
    onOpenArticle: () -> Unit,
    onOpenQuoted: (Route.PostDetail) -> Unit,
    openAtThread: Boolean,
    onOpenedAtThread: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val needsSetUp by viewModel.setUp.needsSetUp.collectAsStateWithLifecycle()
    val composerFocus = remember { ComposerFocusRequest() }

    val split = isExpandedLayout() && uiState.post?.splitsFromThread() == true
    FeedDialog(
        maxWidth = if (split) SplitDialogMaxWidth else 680.dp,
        title = uiState.post?.authorOdinId
            ?.let { stringResource(MR.string.feed_comments_dialog_title, uiState.displayNameFor(it)) }
            ?: stringResource(MR.string.feed_comments_title),
        onDismiss = onDismiss,
    ) {
        SnackbarAboveInput(snackbarHostState) {
            PostDetailBody(
                inDialog = true,
                sideBySide = split,
                openAtThread = openAtThread,
                onOpenedAtThread = onOpenedAtThread,
                uiState = uiState,
                needsSetUp = needsSetUp,
                channels = channels,
                listState = listState,
                threadState = threadState,
                composerFocus = composerFocus,
                draft = viewModel.commentDraft,
                actions = remember(viewModel) { viewModel.actions() },
                onBlockAuthor = rememberBlockUser(koinViewModel(key = "block-from-comments"), snackbarHostState),
                onMediaClick = onMediaClick,
                shareLink = rememberShareLink(snackbarHostState),
                onPostClick = { if (uiState.post?.type == PostType.Article) onOpenArticle() },
                onOpenQuoted = onOpenQuoted,
            )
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
                onContactClick = {
                    onDismiss()
                    onAuthorClick(OdinId(it))
                },
                onDismiss = viewModel::dismissReactors,
            )
        }
    }
    // Closed first, so the dialog doesn't sit over the profile while it slides in.
    CommentEvents(viewModel, snackbarHostState) { onDismiss(); onAuthorClick(it) }
}

@Composable
internal fun CommentEvents(
    viewModel: PostDetailViewModel,
    snackbarHostState: SnackbarHostState,
    onAuthorClick: (OdinId) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val actionFailedMessage = stringResource(MR.string.feed_comment_action_failed)
    val needsSetUpMessage = stringResource(MR.string.feed_needs_set_up_to_comment)
    // Shown from a separate scope so a lingering snackbar can't stall the collector and swallow the next event.
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is PostDetailEvent.NavigateToAuthor -> onAuthorClick(event.odinId)
                is PostDetailEvent.ShowSnackbar -> scope.launch {
                    snackbarHostState.showSnackbar(event.message ?: actionFailedMessage)
                }
                PostDetailEvent.NeedsSetUp -> scope.launch { snackbarHostState.showSnackbar(needsSetUpMessage) }
                else -> Unit
            }
        }
    }
}

@Composable
internal fun FeedDialog(
    title: String,
    onDismiss: () -> Unit,
    maxWidth: Dp = 680.dp,
    maxHeightFraction: Float = 0.9f,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        FeedDialogSurface(title, onDismiss, maxWidth, maxHeightFraction, content)
    }
}

// Outside the Dialog so a screenshot test can draw it on the scene it captures.
@Composable
internal fun FeedDialogSurface(
    title: String,
    onDismiss: () -> Unit,
    maxWidth: Dp = 680.dp,
    maxHeightFraction: Float = 0.9f,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        // The post card draws on surface; any other tone frames it as a card inside the dialog.
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.extraLarge,
        // Wraps its content up to the cap; content that fills (the post thread) takes all of it.
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .widthIn(max = maxWidth)
            .fillMaxWidth()
            .layout { measurable, constraints ->
                val cap = if (constraints.hasBoundedHeight) (constraints.maxHeight * maxHeightFraction).toInt() else constraints.maxHeight
                val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = cap))
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            },
    ) {
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.heightIn(min = 64.dp).padding(start = 24.dp, end = 12.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                val closeLabel = stringResource(MR.string.close)
                WithTooltip(closeLabel) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = closeLabel)
                    }
                }
            }
            HorizontalDivider()
            content()
        }
    }
}
