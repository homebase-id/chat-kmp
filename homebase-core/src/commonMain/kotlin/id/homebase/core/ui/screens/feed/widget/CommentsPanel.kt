package id.homebase.core.ui.screens.feed.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import id.homebase.core.util.isDesktop
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.common.OdinId
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.core.feed.services.ReactAccess
import id.homebase.core.feed.services.isAuthoredBy
import id.homebase.core.ui.screens.feed.PostDetailEvent
import id.homebase.core.ui.screens.feed.PostDetailUiState
import id.homebase.core.ui.screens.feed.PostDetailViewModel
import id.homebase.core.util.buildBlockUrl
import id.homebase.core.util.getUriHandler
import id.homebase.core.widget.WithTooltip
import id.homebase.resources.MR
import id.homebase.resources.close
import id.homebase.resources.feed_comment_action_failed
import id.homebase.resources.feed_comments_title
import id.homebase.resources.feed_comments_title_count
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

internal fun PostDetailUiState.displayNameFor(odinId: OdinId?): String =
    odinId?.let { id -> displayNames[id]?.takeIf { it.isNotBlank() } } ?: odinId?.domainName.orEmpty()

private fun PostDetailUiState.postAllowsComment(): Boolean =
    post == null || post.reactAccess == ReactAccess.All || post.reactAccess == ReactAccess.CommentOnly

// [onClose] is the side sheet's close button; the modal sheet closes by drag, scrim or back.
@Composable
internal fun CommentsPanel(
    uiState: PostDetailUiState,
    snackbarHostState: SnackbarHostState,
    onToggleCommentReaction: (PostCommentItem, String) -> Unit,
    onReply: (PostCommentItem) -> Unit,
    onEdit: (PostCommentItem, String) -> Unit,
    onDelete: (PostCommentItem) -> Unit,
    onBlockAuthor: (OdinId) -> Unit,
    composer: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    onClose: (() -> Unit)? = null,
) {
    val post = uiState.post
    val postAllowsComment = uiState.postAllowsComment()
    val canComment = postAllowsComment && uiState.canReact?.allowsComment != false
    val commentDenial = commentDenial(post != null, postAllowsComment, uiState.canReact)
    val threadState = rememberCommentThreadState()
    val thread = remember(uiState.comments) { threadOf(uiState.comments) }

    CommentsInputHost(modifier) { Column(modifier = Modifier.fillMaxSize()) {
        // The loaded list only: the header preview's total counts rows the list drops, so it would jump.
        val count = if (uiState.isLoadingComments) 0 else uiState.comments.size
        val title = if (count > 0) {
            pluralStringResource(MR.plurals.feed_comments_title_count, count, count)
        } else {
            stringResource(MR.string.feed_comments_title)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(
                start = if (onClose == null) 16.dp else 24.dp,
                end = if (onClose == null) 16.dp else 12.dp,
                top = if (onClose == null) 8.dp else 12.dp,
                bottom = if (onClose == null) 8.dp else 4.dp,
            ),
        ) {
            Text(
                text = title,
                style = if (onClose == null) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = if (onClose == null) TextAlign.Center else TextAlign.Start,
                modifier = Modifier.weight(1f),
            )
            onClose?.let { close ->
                val closeLabel = stringResource(MR.string.close)
                WithTooltip(closeLabel) {
                    IconButton(onClick = close) {
                        Icon(Icons.Filled.Close, contentDescription = closeLabel)
                    }
                }
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            when {
                // The stateIn seed has no post yet; without this the first frame is the empty state.
                uiState.isLoadingComments || post == null -> CommentSkeletons()

                // Reading comments is never gated — only writing is.
                uiState.comments.isEmpty() -> CommentsEmptyState(
                    denial = commentDenial,
                    // Scrolls so the keyboard squeezing the region can't clip it.
                    modifier = Modifier.align(Alignment.Center).verticalScroll(rememberScrollState()),
                )

                else -> LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(vertical = 8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    commentThreadItems(
                        thread = thread,
                        state = threadState,
                        displayNameFor = uiState::displayNameFor,
                        isMine = { it.isAuthoredBy(uiState.selfOdinId) },
                        onToggleCommentReaction = onToggleCommentReaction,
                        onReply = onReply,
                        onEdit = onEdit,
                        onDelete = onDelete,
                        canReply = canComment,
                        permission = uiState.canReact,
                        onBlockAuthor = onBlockAuthor,
                    )
                }
            }

            // Hosted in the list region, not over the whole panel, so the snackbar rides above both the
            // composer and the keyboard without any inset of its own.
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        if (canComment) {
            composer()
        } else if (uiState.comments.isNotEmpty()) {
            commentDenial?.let { CommentDenialNote(it, Modifier.navigationBarsPadding()) }
        }
    }}
}

@Composable
internal fun CommentsSidePane(
    viewModel: PostDetailViewModel,
    onClose: () -> Unit,
    onAuthorClick: (OdinId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val composerFocus = remember { ComposerFocusRequest() }
    val uriHandler = getUriHandler()

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
        modifier = modifier,
    ) {
        CommentsPanel(
            uiState = uiState,
            snackbarHostState = snackbarHostState,
            onToggleCommentReaction = viewModel::toggleCommentReaction,
            onReply = { comment ->
                viewModel.startReply(comment)
                composerFocus.request()
            },
            onEdit = viewModel::editComment,
            onDelete = viewModel::deleteComment,
            onBlockAuthor = { author -> uiState.selfOdinId?.let { uriHandler.openUrl(it.buildBlockUrl(author)) } },
            onClose = onClose,
            composer = {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                    CommentComposer(
                        onSend = viewModel::postComment,
                        replyingToName = uiState.replyingTo
                            ?.let { uiState.displayNameFor(it.originalAuthor ?: it.senderOdinId) },
                        onCancelReply = viewModel::cancelReply,
                        focusRequest = composerFocus,
                        selfOdinId = uiState.selfOdinId,
                        selfName = uiState.selfOdinId?.let(uiState::displayNameFor),
                        draft = viewModel.commentDraft,
                    )
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
    CommentEvents(viewModel, snackbarHostState, onAuthorClick)
}

@Composable
internal fun CommentEvents(
    viewModel: PostDetailViewModel,
    snackbarHostState: SnackbarHostState,
    onAuthorClick: (OdinId) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val actionFailedMessage = stringResource(MR.string.feed_comment_action_failed)
    // Shown from a separate scope so a lingering snackbar can't stall the collector and swallow the next event.
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is PostDetailEvent.NavigateToAuthor -> onAuthorClick(event.odinId)
                is PostDetailEvent.ShowSnackbar -> scope.launch {
                    snackbarHostState.showSnackbar(event.message ?: actionFailedMessage)
                }
                else -> Unit
            }
        }
    }
}

// Pointer presence and Esc for the comment rows: a hover-opened reaction picker can't take keys itself.
internal class CommentsInput(pointer: Boolean) {
    // Desktop always has one; elsewhere the first mouse move turns it on, once.
    var pointer by mutableStateOf(pointer)
    var hasFocus = false
    var escape: (() -> Unit)? = null
    // Takes focus for Esc when nothing in the comments holds it; unlike the heart, it does nothing on Space.
    val sink = FocusRequester()
}

internal val LocalCommentsInput = staticCompositionLocalOf<CommentsInput?> { null }

@Composable
internal fun CommentsInputHost(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val input = remember { CommentsInput(pointer = isDesktop()) }
    CompositionLocalProvider(LocalCommentsInput provides input) {
        Box(
            modifier
                .onFocusChanged { input.hasFocus = it.hasFocus }
                .onPreviewKeyEvent { event ->
                    val close = input.escape
                    if (close != null && event.key == Key.Escape && event.type == KeyEventType.KeyDown) {
                        close()
                        true
                    } else {
                        false
                    }
                }
                .pointerInput(input) {
                    awaitPointerEventScope {
                        while (!input.pointer) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.any { it.type == PointerType.Mouse }) input.pointer = true
                        }
                    }
                },
        ) {
            content()
            Box(Modifier.focusRequester(input.sink).focusable())
        }
    }
}
