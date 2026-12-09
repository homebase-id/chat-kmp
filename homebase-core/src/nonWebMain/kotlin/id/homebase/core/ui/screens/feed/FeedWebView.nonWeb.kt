package id.homebase.core.ui.screens.feed

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import io.github.kdroidfilter.webview.request.RequestInterceptor
import io.github.kdroidfilter.webview.request.WebRequest
import io.github.kdroidfilter.webview.request.WebRequestInterceptResult
import io.github.kdroidfilter.webview.web.WebView
import io.github.kdroidfilter.webview.web.NativeWebView
import io.github.kdroidfilter.webview.web.WebViewNavigator
import io.github.kdroidfilter.webview.web.WebViewState
import io.github.kdroidfilter.webview.web.rememberWebViewNavigator
import io.github.kdroidfilter.webview.web.rememberWebViewState

@Composable
actual fun rememberFeedWebView(
    url: String,
    interceptor: (FeedWebRequest) -> FeedWebRequestDecision,
    startScript: FeedStartScript?,
): FeedWebView {
    val surface = MaterialTheme.colorScheme.surface
    val state = rememberWebViewState(url)
    // Not in onCreated, which every engine paints over; set once, as desktop rebuilds the view on a change.
    remember(state) { state.webSettings.backgroundColor = surface }
    val nativeInterceptor = remember(interceptor) { interceptor.toRequestInterceptor() }
    val navigator = rememberWebViewNavigator(requestInterceptor = nativeInterceptor)
    return remember(state, navigator) {
        KdroidfilterFeedWebView(state, navigator, startScript)
    }
}

@Composable
actual fun PlatformFeedWebView(
    webView: FeedWebView,
    modifier: Modifier,
) {
    val handle = webView as KdroidfilterFeedWebView
    WebView(
        state = handle.nativeState,
        modifier = modifier,
        navigator = handle.nativeNavigator,
        onCreated = { view: NativeWebView ->
            ArticleOpenTrace.step("webview created")
            enableDomStorage(view)
            handle.attach(view)
        },
    )
}

/**
 * Bridges the kdroidfilter `composenativewebview` state/navigator pair to
 * the [FeedWebView] facade in commonMain. Property reads stay Compose-aware:
 * `state.isLoading` etc. read directly from the underlying [WebViewState]
 * (Compose `State`-backed) so reads inside a composition / snapshotFlow
 * correctly re-subscribe.
 */
internal class KdroidfilterFeedWebView(
    val nativeState: WebViewState,
    val nativeNavigator: WebViewNavigator,
    private var startScript: FeedStartScript?,
) : FeedWebView {
    private var view: NativeWebView? = null
    private var registered: StartScriptRegistration? = null

    fun attach(view: NativeWebView) {
        this.view = view
        registered = startScript?.let { addStartScript(view, it) }
    }

    override fun replaceStartScript(startScript: FeedStartScript) {
        if (!feedStartScriptSupported()) return
        this.startScript = startScript
        val view = view ?: return
        registered?.remove()
        registered = addStartScript(view, startScript)
    }

    override val state: FeedWebViewState = object : FeedWebViewState {
        override val isLoading: Boolean get() = nativeState.isLoading
        override val lastLoadedUrl: String? get() = nativeState.lastLoadedUrl
        override val mainFrameErrors: List<FeedWebError>
            get() = nativeState.errorsForCurrentRequest
                .filter { it.isFromMainFrame }
                .map { FeedWebError(it.description) }
    }
    override val controller: FeedWebViewController = object : FeedWebViewController {
        override fun loadUrl(url: String) = nativeNavigator.loadUrl(url)
        override fun evaluateJavaScript(script: String, onResult: ((String?) -> Unit)?) {
            if (onResult == null) nativeNavigator.evaluateJavaScript(script)
            else nativeNavigator.evaluateJavaScript(script, onResult)
        }
        override fun stopLoading() = nativeNavigator.stopLoading()
        override fun navigateBack() = nativeNavigator.navigateBack()
    }
}

internal fun ((FeedWebRequest) -> FeedWebRequestDecision).toRequestInterceptor(): RequestInterceptor =
    object : RequestInterceptor {
        override fun onInterceptUrlRequest(
            request: WebRequest,
            navigator: WebViewNavigator,
        ): WebRequestInterceptResult {
            val decision = this@toRequestInterceptor(
                FeedWebRequest(url = request.url, isForMainFrame = request.isForMainFrame)
            )
            return when (decision) {
                FeedWebRequestDecision.Allow -> WebRequestInterceptResult.Allow
                FeedWebRequestDecision.Reject -> WebRequestInterceptResult.Reject
            }
        }
    }

internal fun interface StartScriptRegistration {
    fun remove()
}

/** Registers [startScript] for every later load, as [FeedStartScript] states, until the registration is removed. */
internal expect fun addStartScript(view: NativeWebView, startScript: FeedStartScript): StartScriptRegistration

/** Android's WebView ships with DOM storage (localStorage) off; desktop and iOS engines default it on. */
internal expect fun enableDomStorage(view: NativeWebView)
actual val FeedWebViewAvailable: Boolean = true
