package id.homebase.chat.widget

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
class ComposerLinkPreview {
    internal var cancelledUrls: Set<String> = emptySet()
    internal var lastFetchedUrl: String? = null
    internal var staged: LinkPreview? = null
    // The server may return a different url than the one asked for, so compare against what was asked.
    internal var stagedForUrl: String? = null
    internal val stagedUrl: String? get() = staged?.let { stagedForUrl ?: it.url }
    internal var onStagedChange: (LinkPreview?) -> Unit = {}

    var loadingUrl by mutableStateOf<String?>(null)
        internal set

    fun remove() {
        val url = stagedUrl ?: return
        cancelledUrls = cancelledUrls + url
        onStagedChange(null)
    }

    fun cancelLoading() {
        val url = loadingUrl ?: return
        cancelledUrls = cancelledUrls + url
        loadingUrl = null
    }
}

@Composable
fun rememberComposerLinkPreview(
    text: () -> CharSequence,
    staged: LinkPreview?,
    onStagedChange: (LinkPreview?) -> Unit,
    state: ComposerLinkPreview = remember { ComposerLinkPreview() },
): ComposerLinkPreview {
    val provider: LinkPreviewProvider = koinInject()
    SideEffect {
        state.staged = staged
        state.onStagedChange = onStagedChange
    }
    val currentText by rememberUpdatedState(text)
    val detectedUrl by remember {
        derivedStateOf { URL_REGEX.find(currentText())?.value?.let(::normalizeUrlScheme) }
    }

    // Keyed on the URL, not the text: typing around the link must not cancel an in-flight fetch.
    LaunchedEffect(detectedUrl) {
        val url = detectedUrl
        if (url == null) {
            if (state.staged != null) state.onStagedChange(null)
            state.cancelledUrls = emptySet()
            state.lastFetchedUrl = null
            return@LaunchedEffect
        }

        if (state.stagedUrl?.let { it != url } == true) state.onStagedChange(null)
        if (url in state.cancelledUrls || url == state.lastFetchedUrl) return@LaunchedEffect

        delay(250)
        state.loadingUrl = url
        try {
            val preview = provider.getLinkPreview(url)
            if (preview != null && url !in state.cancelledUrls) {
                state.lastFetchedUrl = url
                state.stagedForUrl = url
                state.onStagedChange(preview)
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
