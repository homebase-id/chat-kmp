package id.homebase.chat.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import id.homebase.chat.conversationlist.MessageListUiState
import id.homebase.chat.services.LoadFailure
import id.homebase.chat.services.PaginatedConversationState
import id.homebase.core.util.FailureReason
import id.homebase.core.util.boundedFirstVisibleItemIndex
import id.homebase.resources.MR
import id.homebase.resources.chat_error_load_older_messages
import id.homebase.resources.mini_app_try_again
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

/** Loads the next window from the server when the list comes near its top and this device has nothing older. */
@Composable
internal fun LoadOlderFromServerNearTop(listState: LazyListState, conversationId: Uuid, uiState: MessageListUiState, onLoad: () -> Unit) {
    val canLoad = !uiState.isLoadingMessages && !uiState.hasOlderMessages && uiState.serverHasMoreOlder &&
        !uiState.isLoadingOlderFromServer && uiState.olderFromServerFailure == null
    val load by rememberUpdatedState(onLoad)
    LaunchedEffect(listState, conversationId, canLoad, uiState.filledFrom) {
        if (!canLoad) return@LaunchedEffect
        // Until the frame a page came in with is laid out, the list looks as near its top as before.
        withFrameNanos { }
        snapshotFlow { listState.isNearTop() }.first { it }
        load()
    }
}

internal fun LazyListState.isNearTop(): Boolean {
    val first = boundedFirstVisibleItemIndex(layoutInfo.totalItemsCount) ?: return false
    return first < PaginatedConversationState.LOAD_MORE_THRESHOLD
}

/**
 * The first or last row while there are more messages that way. Empty until they are asked for: a spinner that never ends
 * reads as a hang. After a [failure] it says why, and offers to try again when that can help.
 */
@Composable
internal fun MoreMessagesRow(isLoading: Boolean, modifier: Modifier = Modifier, failure: LoadFailure? = null, onTryAgain: () -> Unit = {}) {
    Box(modifier.fillMaxWidth().heightIn(min = 56.dp), contentAlignment = Alignment.Center) {
        when {
            isLoading -> CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            failure != null -> Column(Modifier.padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val reason = when (val reason = failure.reason) {
                    is FailureReason.Known -> stringResource(reason.res)
                    is FailureReason.Quoted -> reason.text
                }
                Text(
                    text = stringResource(MR.string.chat_error_load_older_messages, reason),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (failure.canTryAgain) TextButton(onClick = onTryAgain) { Text(stringResource(MR.string.mini_app_try_again)) }
            }
        }
    }
}
