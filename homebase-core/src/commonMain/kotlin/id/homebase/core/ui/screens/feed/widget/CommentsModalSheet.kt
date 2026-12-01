package id.homebase.core.ui.screens.feed.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.common.OdinId
import id.homebase.core.feed.services.ReactAccess
import id.homebase.core.feed.services.isAuthoredBy
import id.homebase.core.feed.services.threadRootId
import id.homebase.core.util.buildBlockUrl
import id.homebase.core.util.getUriHandler
import id.homebase.core.util.rememberKeyboardPanelState
import id.homebase.core.util.sheetComposerInset
import id.homebase.core.ui.screens.feed.PostDetailEvent
import id.homebase.core.ui.screens.feed.PostDetailViewModel
import id.homebase.core.widget.rememberExpandedSheetState
import id.homebase.resources.MR
import id.homebase.resources.feed_comment_action_failed
import id.homebase.resources.feed_comments_title
import id.homebase.resources.feed_comments_title_count
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.uuid.Uuid

// Reuses [PostDetailViewModel] keyed by [postId]; the post itself isn't re-rendered here — it's already
// visible in the feed behind the sheet.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommentsModalSheet(
    postId: Uuid,
    onDismiss: () -> Unit,
    onAuthorClick: (OdinId) -> Unit,
    viewModel: PostDetailViewModel = koinViewModel(key = "feed-comments-$postId") {
        parametersOf(postId)
    },
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val sheetState = rememberExpandedSheetState()
    val uriHandler = getUriHandler()
    // The sheet needs its OWN host: the timeline's Scaffold snackbar renders behind it (a separate window on
    // Android), so a failed post/edit/delete would otherwise vanish.
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val actionFailedMessage = stringResource(MR.string.feed_comment_action_failed)

    val displayNameFor: (OdinId?) -> String = { odinId ->
        odinId?.let { id -> uiState.displayNames[id]?.takeIf { it.isNotBlank() } }
            ?: odinId?.domainName.orEmpty()
    }

    val post = uiState.post
    val postAllowsComment = post == null ||
        post.reactAccess == ReactAccess.All ||
        post.reactAccess == ReactAccess.CommentOnly
    val canComment = postAllowsComment && uiState.canReact?.allowsComment != false
    val commentDenial = commentDenial(post != null, postAllowsComment, uiState.canReact)

    // Read the IME *outside* the sheet: an iOS sheet is lifted onto the keyboard and reads it as 0 inside.
    val composerPanel = rememberKeyboardPanelState()
    val composerFocus = remember { ComposerFocusRequest() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // Zero insets: the defaults pad inside the draggable surface, so sheet height would track sheet position
        // and the anchors oscillate on fling. The composer below owns the bottom inset instead.
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        // Read inside the sheet: on Android the sheet content lives in its own window, so the host's focus
        // manager doesn't drive the IME that's actually up.
        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        val commentsListState = rememberLazyListState()
        val threadState = rememberCommentThreadState()
        val thread = remember(uiState.comments) { threadOf(uiState.comments) }

        // The sheet going away must take the keyboard with it. Covers every dismissal path (swipe, scrim, back, nav).
        DisposableEffect(Unit) {
            onDispose {
                focusManager.clearFocus()
                keyboardController?.hide()
            }
        }

        // With the composer pinned, scrolling the thread is the only way to put the keyboard away short of sending.
        LaunchedEffect(commentsListState) {
            snapshotFlow { commentsListState.isScrollInProgress }.collect { scrolling ->
                if (scrolling) {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                }
            }
        }

        Column(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            // The loaded list only: the header preview's total counts rows the list drops, so it would jump.
            val count = if (uiState.isLoadingComments) 0 else uiState.comments.size
            Text(
                text = if (count > 0) {
                    pluralStringResource(MR.plurals.feed_comments_title_count, count, count)
                } else {
                    stringResource(MR.string.feed_comments_title)
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )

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
                        state = commentsListState,
                        contentPadding = PaddingValues(vertical = 8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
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
                            onEdit = { comment, newBody -> viewModel.editComment(comment, newBody) },
                            onDelete = viewModel::deleteComment,
                            canReply = canComment,
                            permission = uiState.canReact,
                            onBlockAuthor = { author ->
                                uiState.selfOdinId?.let {
                                    uriHandler.openUrl(it.buildBlockUrl(author))
                                }
                            },
                        )
                    }
                }

                // Hosted in the list region, not over the whole sheet, so the snackbar rides above both the
                // composer and the keyboard without any inset of its own.
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }

            if (canComment) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .sheetComposerInset(composerPanel, WindowInsets.ime),
                ) {
                    CommentComposer(
                        onSend = { text, attachment ->
                            uiState.replyingTo?.let { threadState.expanded += it.threadRootId }
                            viewModel.postComment(text, attachment)
                        },
                        replyingToName = uiState.replyingTo
                            ?.let { displayNameFor(it.originalAuthor ?: it.senderOdinId) },
                        replyMention = uiState.replyingTo
                            ?.takeIf { it.replyToId != null }
                            ?.let { it.originalAuthor ?: it.senderOdinId },
                        onCancelReply = viewModel::cancelReply,
                        bottomPanel = composerPanel,
                        keyboardHandledByHost = true,
                        focusRequest = composerFocus,
                        selfOdinId = uiState.selfOdinId,
                        selfName = uiState.selfOdinId?.let(displayNameFor),
                    )
                }
            } else if (uiState.comments.isNotEmpty()) {
                commentDenial?.let { CommentDenialNote(it, Modifier.navigationBarsPadding()) }
            }
        }
    }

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
