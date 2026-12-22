package id.homebase.chat.widget

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import co.touchlab.kermit.Logger
import id.homebase.api.client.link.LinkPreview
import id.homebase.api.client.link.LinkPreviewProvider
import id.homebase.api.util.normalizeUrlScheme
import id.homebase.core.util.URL_REGEX
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.koin.compose.koinInject

/** Stages a preview for the first link in a composer's text; a link the user dismissed isn't fetched again. */
@Stable
class ComposerLinkPreview internal constructor() {
    internal var cancelledUrls by mutableStateOf<Set<String>>(emptySet())
    internal var lastFetchedUrl by mutableStateOf<String?>(null)

    var loadingUrl by mutableStateOf<String?>(null)
        internal set

    fun dismiss(url: String) {
        cancelledUrls = cancelledUrls + url
    }

    fun cancelLoading() {
        val url = loadingUrl ?: return
        dismiss(url)
        loadingUrl = null
    }
}

@Composable
fun rememberComposerLinkPreview(
    text: () -> String,
    staged: LinkPreview?,
    onStagedChange: (LinkPreview?) -> Unit,
): ComposerLinkPreview {
    val provider: LinkPreviewProvider = koinInject()
    val state = remember { ComposerLinkPreview() }
    val currentStaged by rememberUpdatedState(staged)
    val currentOnStagedChange by rememberUpdatedState(onStagedChange)
    val currentText by rememberUpdatedState(text)
    val detectedUrl by remember {
        derivedStateOf { URL_REGEX.find(currentText())?.value?.let(::normalizeUrlScheme) }
    }

    // Keyed on the URL, not the text: typing around the link must not cancel an in-flight fetch.
    LaunchedEffect(detectedUrl) {
        val url = detectedUrl
        if (url == null) {
            if (currentStaged != null) currentOnStagedChange(null)
            state.cancelledUrls = emptySet()
            state.lastFetchedUrl = null
            return@LaunchedEffect
        }

        if (currentStaged?.url?.let { it != url } == true) currentOnStagedChange(null)
        if (url in state.cancelledUrls || url == state.lastFetchedUrl) return@LaunchedEffect

        delay(250)
        state.loadingUrl = url
        try {
            val preview = provider.getLinkPreview(url)
            if (preview != null && url !in state.cancelledUrls) {
                state.lastFetchedUrl = url
                currentOnStagedChange(preview)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e) { "Link preview fetch failed" }
        } finally {
            if (state.loadingUrl == url) state.loadingUrl = null
        }
    }
    return state
}
