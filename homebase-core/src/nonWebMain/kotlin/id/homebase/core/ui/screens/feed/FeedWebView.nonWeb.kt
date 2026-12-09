package id.homebase.core.ui.screens.feed

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import io.github.kdroidfilter.webview.request.RequestInterceptor
import io.github.kdroidfilter.webview.request.WebRequest
import io.github.kdroidfilter.webview.request.WebRequestInterceptResult
import io.github.kdroidfilter.webview.web.LoadingState
import io.github.kdroidfilter.webview.web.NativeWebView
import io.github.kdroidfilter.webview.web.WebContent
import io.github.kdroidfilter.webview.web.WebView
import io.github.kdroidfilter.webview.web.WebViewFactoryParam
import io.github.kdroidfilter.webview.web.WebViewNavigator
import io.github.kdroidfilter.webview.web.WebViewState
import io.github.kdroidfilter.webview.web.rememberWebViewNavigator
import io.github.kdroidfilter.webview.web.rememberWebViewState
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

@Composable
actual fun rememberFeedWebView(
    url: String,
    interceptor: (FeedWebRequest) -> FeedWebRequestDecision,
    startScript: FeedStartScript?,
    reusable: Boolean,
): FeedWebView {
    val surface = MaterialTheme.colorScheme.surface
    // Taken once: the screen keeps the view it opened with.
    val spare = remember { startScript?.takeIf { reusable }?.let(FeedWebViewPool::take) }
    // A taken view already shows a page, so the library must not load [url] into it.
    val state = if (spare != null) remember { WebViewState(WebContent.NavigatorOnly) } else rememberWebViewState(url)
    // Not in onCreated, which every engine paints over.
    remember(state) { state.webSettings.backgroundColor = surface }
    // Desktop builds its view with the colour and would rebuild it for a new one.
    if (feedWebViewReusable) LaunchedEffect(state, surface) { state.webSettings.backgroundColor = surface }
    val nativeInterceptor = remember(interceptor) { interceptor.toRequestInterceptor() }
    val navigator = rememberWebViewNavigator(requestInterceptor = nativeInterceptor)
    return remember(state, navigator) {
        KdroidfilterFeedWebView(state, navigator, url, startScript, reusable, spare)
    }
}

actual fun warmFeedWebView(url: String, startScript: FeedStartScript) = FeedWebViewPool.warm(url, startScript)

private val mainScope = MainScope()

actual fun dropKeptFeedWebView() {
    mainScope.launch { FeedWebViewPool.endSession() }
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
        onCreated = handle::attach,
        onDispose = handle::release,
        factory = handle.factory,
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
    private val url: String,
    private var startScript: FeedStartScript?,
    private val reusable: Boolean,
    private val spare: FeedWebViewSpare?,
) : FeedWebView {
    private var view: NativeWebView? = null
    private var registered: StartScriptRegistration? = spare?.registration
    private val session = FeedWebViewPool.session

    val factory: (WebViewFactoryParam) -> NativeWebView = { param ->
        spare?.view?.also { adoptFeedWebView(it, param) } ?: newFeedWebView(param)
    }

    fun attach(view: NativeWebView) {
        this.view = view
        if (spare != null) {
            ArticleOpenTrace.step("webview reused")
            runInFeedWebView(view, inPageNavigation(url))
            return
        }
        ArticleOpenTrace.step("webview created")
        enableDomStorage(view)
        registered = startScript?.let { addStartScript(view, it) }
    }

    fun release(view: NativeWebView) {
        val script = startScript
        val registration = registered
        val loadedCleanly = !state.isLoading && state.mainFrameErrors.isEmpty() &&
            script != null && state.lastLoadedUrl?.startsWith("${script.origin}/") == true
        if (reusable && loadedCleanly && registration != null && feedWebViewReusable) {
            FeedWebViewPool.park(FeedWebViewSpare(view, script, registration), session)
        } else {
            destroyFeedWebView(view)
        }
    }

    override fun replaceStartScript(startScript: FeedStartScript) {
        if (!feedStartScriptSupported()) return
        this.startScript = startScript
        val view = view ?: return
        registered?.remove()
        registered = addStartScript(view, startScript)
    }

    override val state: FeedWebViewState = object : FeedWebViewState {
        // A taken view's page finished loading before this screen; the library never saw it load.
        private val pageWasLoaded get() = spare != null && nativeState.loadingState is LoadingState.Initializing
        override val isLoading: Boolean get() = !pageWasLoaded && nativeState.isLoading
        override val lastLoadedUrl: String? get() = nativeState.lastLoadedUrl ?: url.takeIf { pageWasLoaded }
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

/**
 * Moves the web app already on the page to [url] without a page load, as its own links do, and keeps
 * [NAV_PENDING] set until the new route has painted, so the page isn't shown with the previous article.
 */
internal fun inPageNavigation(url: String): String {
    val target = JsonPrimitive(url).toString()
    return """
        if (location.href !== $target) {
            window.$NAV_PENDING = true;
            history.replaceState(null, '', $target);
            scrollTo(0, 0);
            dispatchEvent(new PopStateEvent('popstate'));
            requestAnimationFrame(() => requestAnimationFrame(() => { window.$NAV_PENDING = false; }));
        }
    """.trimIndent()
}

internal class FeedWebViewSpare(
    val view: NativeWebView,
    val startScript: FeedStartScript,
    val registration: StartScriptRegistration,
) {
    /** False until its first load lands on the feed app: before that it can't move to another article. */
    var ready = true
}

/** One signed-in page kept between article opens, main thread only; only reused with the very same start script. */
internal object FeedWebViewPool {
    private var spare: FeedWebViewSpare? = null
    private var warming = false

    /** Moves on when the identity's session ends, so a page signed in before it is never kept after it. */
    var session = 0
        private set

    fun take(startScript: FeedStartScript): FeedWebViewSpare? =
        keptFor(startScript)?.takeIf { it.ready }?.also { spare = null }

    fun park(kept: FeedWebViewSpare, session: Int) {
        drop()
        if (session != this.session) return destroyFeedWebView(kept.view)
        spare = kept
        val feedApp = "${kept.startScript.origin}/apps/feed"
        parkFeedWebView(
            kept.view,
            onPageFinished = { url -> if (url.startsWith(feedApp)) kept.ready = true else discard(kept.view) },
            onBroken = { discard(kept.view) },
        )
    }

    fun warm(url: String, startScript: FeedStartScript) {
        if (warming || !feedWebViewReusable) return
        keptFor(startScript)?.let { kept ->
            if (kept.ready) runInFeedWebView(kept.view, inPageNavigation(url))
            return
        }
        warming = true
        val session = session
        createSpareFeedWebView { view ->
            warming = false
            if (view == null) return@createSpareFeedWebView
            if (spare != null) return@createSpareFeedWebView destroyFeedWebView(view)
            enableDomStorage(view)
            val kept = FeedWebViewSpare(view, startScript, addStartScript(view, startScript)).apply { ready = false }
            park(kept, session)
            if (spare === kept) loadFeedWebView(view, url)
        }
    }

    fun endSession() {
        session++
        drop()
    }

    private fun drop() {
        spare?.let { discard(it.view) }
    }

    private fun keptFor(startScript: FeedStartScript): FeedWebViewSpare? {
        val kept = spare ?: return null
        if (kept.startScript.script == startScript.script) return kept
        drop()
        return null
    }

    private fun discard(view: NativeWebView) {
        if (spare?.view !== view) return
        spare = null
        destroyFeedWebView(view)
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

/** True on Android and iOS, where a view outlives its screen, [FeedWebViewPool] keeps one, and a live view repaints in a new background colour. */
internal expect val feedWebViewReusable: Boolean

/** A view that [parkFeedWebView] and [destroyFeedWebView] can handle, for the library to create a screen's view with. */
internal expect fun newFeedWebView(param: WebViewFactoryParam): NativeWebView

/** Readies a kept view to show on a new screen, whose host [param] describes. */
internal expect fun adoptFeedWebView(view: NativeWebView, param: WebViewFactoryParam)

/**
 * Creates a hidden view for [FeedWebViewPool.warm] and calls [onCreated] once on the main thread, with null
 * if the engine failed to start. Never calls it where views aren't reusable.
 */
internal expect fun createSpareFeedWebView(onCreated: (NativeWebView?) -> Unit)

/** Starts loading [url] in a kept view; the main thread only. */
internal expect fun loadFeedWebView(view: NativeWebView, url: String)

/** Runs [script] in a kept view's page and ignores its result; the main thread only. */
internal expect fun runInFeedWebView(view: NativeWebView, script: String)

/**
 * Detaches a kept view from its last screen. [onPageFinished] gets the URL of each main-frame load that then
 * finishes; [onBroken] fires if one fails or the renderer dies.
 */
internal expect fun parkFeedWebView(view: NativeWebView, onPageFinished: (String) -> Unit, onBroken: () -> Unit)

/** Frees a view no screen will show again; the main thread only, once per view. */
internal expect fun destroyFeedWebView(view: NativeWebView)
actual val FeedWebViewAvailable: Boolean = true
