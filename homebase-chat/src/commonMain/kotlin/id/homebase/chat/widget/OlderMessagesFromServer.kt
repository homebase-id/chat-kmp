package id.homebase.chat.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.unit.dp
import id.homebase.chat.conversationlist.MessageListUiState
import id.homebase.chat.services.PaginatedConversationState
import id.homebase.core.util.boundedFirstVisibleItemIndex
import id.homebase.resources.MR
import id.homebase.resources.mini_app_try_again
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

/** Loads the next window from the server when the list comes near its top and this device has nothing older. */
@Composable
internal fun LoadOlderFromServerNearTop(listState: LazyListState, conversationId: Uuid, uiState: MessageListUiState, onLoad: () -> Unit) {
    val canLoad = !uiState.isLoadingMessages && !uiState.hasOlderMessages && uiState.serverHasMoreOlder &&
        !uiState.isLoadingOlderFromServer && !uiState.olderFromServerFailed
    val load by rememberUpdatedState(onLoad)
    LaunchedEffect(listState, conversationId, canLoad, uiState.olderPagesFromServer) {
        if (!canLoad) return@LaunchedEffect
        // Until the frame a page came in with is laid out, the list looks as near its top as before.
        withFrameNanos { }
        snapshotFlow { listState.isNearTop() }.first { it }
        load()
    }
}

private fun LazyListState.isNearTop(): Boolean {
    val total = layoutInfo.totalItemsCount
    return total > 0 && (boundedFirstVisibleItemIndex(total) ?: return false) < PaginatedConversationState.LOAD_MORE_THRESHOLD
}

/** The top row while there may be older messages on the server. */
@Composable
internal fun OlderFromServerRow(isLoading: Boolean, failed: Boolean, onTryAgain: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().heightIn(min = 56.dp), contentAlignment = Alignment.Center) {
        when {
            isLoading -> CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            failed -> TextButton(onClick = onTryAgain) { Text(stringResource(MR.string.mini_app_try_again)) }
        }
    }
}
