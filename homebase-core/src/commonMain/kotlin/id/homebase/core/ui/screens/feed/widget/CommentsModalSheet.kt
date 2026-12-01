package id.homebase.core.ui.screens.feed.widget

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.common.OdinId
import id.homebase.core.ui.screens.feed.PostDetailViewModel
import id.homebase.core.util.buildBlockUrl
import id.homebase.core.util.getUriHandler
import id.homebase.core.util.rememberKeyboardPanelState
import id.homebase.core.util.sheetComposerInset
import id.homebase.core.widget.rememberExpandedSheetState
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

        CommentsPanel(
            uiState = uiState,
            snackbarHostState = snackbarHostState,
            listState = commentsListState,
            onToggleCommentReaction = viewModel::toggleCommentReaction,
            onReply = { comment ->
                viewModel.startReply(comment)
                composerFocus.request()
            },
            onEdit = viewModel::editComment,
            onDelete = viewModel::deleteComment,
            onBlockAuthor = { author -> uiState.selfOdinId?.let { uriHandler.openUrl(it.buildBlockUrl(author)) } },
            composer = {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .sheetComposerInset(composerPanel, WindowInsets.ime),
                ) {
                    CommentComposer(
                        onSend = viewModel::postComment,
                        replyingToName = uiState.replyingTo
                            ?.let { uiState.displayNameFor(it.originalAuthor ?: it.senderOdinId) },
                        replyMention = uiState.replyMention,
                        onCancelReply = viewModel::cancelReply,
                        bottomPanel = composerPanel,
                        keyboardHandledByHost = true,
                        focusRequest = composerFocus,
                        selfOdinId = uiState.selfOdinId,
                        selfName = uiState.selfOdinId?.let(uiState::displayNameFor),
                        draft = viewModel.commentDraft,
                    )
                }
            },
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.92f),
        )
    }

    CommentEvents(viewModel, snackbarHostState, onAuthorClick)
}
