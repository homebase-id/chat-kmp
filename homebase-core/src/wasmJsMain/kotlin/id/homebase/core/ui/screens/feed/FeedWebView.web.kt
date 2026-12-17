package id.homebase.core.ui.screens.feed

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier

// No WebView on wasmJs; ArticleWeb checks FeedWebViewAvailable before it shows one.

@Composable
actual fun rememberFeedWebView(
    url: String,
    interceptor: (FeedWebRequest) -> FeedWebRequestDecision,
    startScript: FeedStartScript?,
    reusable: Boolean,
): FeedWebView = remember(url) { NoopFeedWebView }

actual fun warmFeedWebView(url: String, startScript: FeedStartScript) = Unit

actual fun dropKeptFeedWebView() = Unit

@Composable
actual fun PlatformFeedWebView(
    webView: FeedWebView,
    modifier: Modifier,
) = Box(modifier)

actual fun feedStartScriptSupported(): Boolean = false

private object NoopFeedWebView : FeedWebView {
    override fun replaceStartScript(startScript: FeedStartScript) = Unit
    override val state: FeedWebViewState = object : FeedWebViewState {
        override val isLoading: Boolean = false
        override val lastLoadedUrl: String? = null
        override val mainFrameErrors: List<FeedWebError> = emptyList()
    }
    override val controller: FeedWebViewController = object : FeedWebViewController {
        override fun loadUrl(url: String) {}
        override fun evaluateJavaScript(script: String, onResult: ((String?) -> Unit)?) {
            onResult?.invoke(null)
        }
        override fun stopLoading() {}
        override fun navigateBack() {}
    }
}

actual val FeedWebViewAvailable: Boolean = false
