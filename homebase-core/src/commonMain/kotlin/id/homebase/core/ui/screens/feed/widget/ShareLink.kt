package id.homebase.core.ui.screens.feed.widget

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import id.homebase.core.util.getUriHandler
import id.homebase.resources.MR
import id.homebase.resources.copied_to_clipboard
import id.homebase.resources.feed_post_share_failed
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
fun rememberShareLink(snackbarHostState: SnackbarHostState): (String) -> Unit {
    val uriHandler = getUriHandler()
    val scope = rememberCoroutineScope()
    val copied = stringResource(MR.string.copied_to_clipboard)
    val failed = stringResource(MR.string.feed_post_share_failed)
    return remember(uriHandler, scope, snackbarHostState, copied, failed) {
        { link ->
            uriHandler.shareText(
                link,
                onError = { scope.launch { snackbarHostState.showSnackbar(failed) } },
                onCopied = { scope.launch { snackbarHostState.showSnackbar(copied) } },
            )
        }
    }
}
