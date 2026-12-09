package id.homebase.core.ui.screens.feed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier

/**
 * Compose-aware, read-only snapshot of the Feed WebView's state. Properties
 * are backed by Compose `State` on platforms with a real WebView, so reads
 * inside composition / snapshotFlow correctly re-subscribe.
 *
 * The platform facade lives here so commonMain code (FeedScreen) never
 * references the kdroidfilter `composenativewebview` types directly — that
 * library has no wasmJs artifact and must stay off the commonMain
 * dependency graph. See step 9b of the WASM pre-flight plan.
 */
@Stable
interface FeedWebViewState {
    val isLoading: Boolean
    val lastLoadedUrl: String?
    /**
     * Errors that affected the **main frame** of the current request. Sub-frame
     * errors (iframes, scripts) are filtered out at the facade boundary so
     * commonMain doesn't have to know what a sub-frame is.
     */
    val mainFrameErrors: List<FeedWebError>
}

@Immutable
data class FeedWebError(val description: String)

/** Imperative controls for the Feed WebView. */
@Stable
interface FeedWebViewController {
    fun loadUrl(url: String)
    /**
     * [onResult] gets the engine's own text for the value, which differs by platform: a number reads "1" on
     * Android and desktop but "1.0" on iOS, so read numbers with [isJsOne]; null on web, which has no engine.
     */
    fun evaluateJavaScript(script: String, onResult: ((String?) -> Unit)? = null)
    fun stopLoading()
    fun navigateBack()
}

internal fun isJsOne(result: String?): Boolean = result?.toDoubleOrNull() == 1.0

/** Subset of a WebView request that the Feed's interceptor cares about. */
@Immutable
data class FeedWebRequest(val url: String, val isForMainFrame: Boolean)

sealed interface FeedWebRequestDecision {
    data object Allow : FeedWebRequestDecision
    data object Reject : FeedWebRequestDecision
}

/** Composite handle bundling state + controller; what FeedScreen sees. */
@Stable
interface FeedWebView {
    val state: FeedWebViewState
    val controller: FeedWebViewController
    /** Takes effect from the next load; does nothing where [feedStartScriptSupported] is false. */
    fun replaceStartScript(startScript: FeedStartScript)
}

/**
 * Constructs the platform WebView state + controller for [url], wiring the
 * given [interceptor] for main-frame navigation decisions. On platforms
 * without a real WebView (wasmJs) returns a no-op handle. Elsewhere the native view's background is the
 * theme's surface colour from its first frame; on Android and iOS it follows a later theme change too.
 *
 * With [reusable] and a [startScript], on Android and iOS: the view may be the page [warmFeedWebView] or a
 * closed screen left signed in with the same [startScript], which then only changes its route to [url]
 * (no page load); and when this screen closes, a page that loaded cleanly is kept for the next one.
 * Desktop and web always load [url] in a new view.
 */
@Composable
expect fun rememberFeedWebView(
    url: String,
    interceptor: (FeedWebRequest) -> FeedWebRequestDecision,
    startScript: FeedStartScript? = null,
    reusable: Boolean = false,
): FeedWebView

/**
 * Loads [url] signed in with [startScript] in a hidden view, unless one is already kept, for the next
 * reusable [rememberFeedWebView] to take: the web app's code is then fetched, cached and running before the
 * first open. Does nothing on desktop and web.
 */
expect fun warmFeedWebView(url: String, startScript: FeedStartScript)

/**
 * Holds the view [warmFeedWebView] keeps in the window, out of sight, while this is composed: Android's
 * WebView doesn't run a page it hasn't laid out in a window. Shows nothing and takes no room on any platform.
 */
@Composable
expect fun KeptFeedWebViewAnchor()

/**
 * [script] runs at document start of every frame from [origin] and no other: the engine filters where it can
 * (Android), the script always. Stays registered for every later load until replaced.
 */
@Immutable
class FeedStartScript(val origin: String, val injectionScript: String) {
    val originCheck: String get() = "location.origin === '$origin'"
    val script: String get() = "if ($originCheck) {\n$injectionScript\n}"

    override fun toString() = "FeedStartScript($origin)"
}

/** True on iOS, and on Android with WebView's DOCUMENT_START_SCRIPT; desktop and web inject after load. */
expect fun feedStartScriptSupported(): Boolean

/**
 * Renders the platform WebView bound to [webView]. Must be called with the
 * same [webView] instance returned by [rememberFeedWebView].
 */
@Composable
expect fun PlatformFeedWebView(
    webView: FeedWebView,
    modifier: Modifier,
)

/** False where [PlatformFeedWebView] cannot render a page (wasmJs); callers open the browser instead. */
expect val FeedWebViewAvailable: Boolean
