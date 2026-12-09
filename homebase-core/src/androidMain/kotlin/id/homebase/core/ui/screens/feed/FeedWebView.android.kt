package id.homebase.core.ui.screens.feed

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.viewinterop.AndroidView
import android.content.MutableContextWrapper
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewStartUpConfig
import io.github.kdroidfilter.webview.web.NativeWebView
import io.github.kdroidfilter.webview.web.WebViewFactoryParam
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import org.koin.mp.KoinPlatformTools

internal actual fun enableDomStorage(view: NativeWebView) {
    view.settings.domStorageEnabled = true
}

actual fun feedStartScriptSupported(): Boolean =
    WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

internal actual fun addStartScript(view: NativeWebView, startScript: FeedStartScript): StartScriptRegistration {
    val handler = WebViewCompat.addDocumentStartJavaScript(view, startScript.script, setOf(startScript.origin))
    return StartScriptRegistration(handler::remove)
}

internal actual val feedWebViewReusable: Boolean = true

internal actual val feedWebViewTakesNewBackground: Boolean = true

/** The library destroys a view when its screen closes; this one waits for [destroyFeedWebView] instead. */
private class KeepableWebView(context: MutableContextWrapper) : WebView(context) {
    override fun destroy() = Unit

    fun destroyNow() = super.destroy()
}

private val appContext: Context get() = KoinPlatformTools.defaultContext().get().get<Context>().applicationContext

// Borrows the showing Activity while on screen, so it isn't held once the view is kept.
internal actual fun newFeedWebView(param: WebViewFactoryParam): NativeWebView =
    KeepableWebView(MutableContextWrapper(param.context))

internal actual fun adoptFeedWebView(view: NativeWebView, param: WebViewFactoryParam) {
    (view.parent as? ViewGroup)?.removeView(view)
    (view.context as MutableContextWrapper).baseContext = param.context
}

// Loads WebView's code off the main thread first, which on a slow phone is most of a first view's cost.
@OptIn(WebViewCompat.ExperimentalAsyncStartUp::class)
internal actual fun createSpareFeedWebView(onCreated: (NativeWebView) -> Unit) {
    val context = appContext
    val config = WebViewStartUpConfig.Builder(Dispatchers.IO.asExecutor()).build()
    WebViewCompat.startUpWebView(context, config) { onCreated(KeepableWebView(MutableContextWrapper(context))) }
}

// Waits for KeptFeedWebViewAnchor to put the view in the window: a page loaded outside one never runs.
internal actual fun loadFeedWebView(view: NativeWebView, url: String) {
    view.post { view.loadUrl(url) }
}

internal actual fun runInFeedWebView(view: NativeWebView, script: String) = view.evaluateJavascript(script, null)

internal actual fun parkFeedWebView(view: NativeWebView, onBroken: () -> Unit) {
    (view.context as MutableContextWrapper).baseContext = appContext
    view.webChromeClient = null
    view.webViewClient = object : WebViewClient() {
        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) onBroken()
        }

        // Returning false takes the whole app down with the renderer.
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            onBroken()
            return true
        }
    }
}

internal actual fun destroyFeedWebView(view: NativeWebView) {
    (view.parent as? ViewGroup)?.removeView(view)
    (view as? KeepableWebView)?.destroyNow() ?: view.destroy()
}

@Composable
actual fun KeptFeedWebViewAnchor() {
    val view = FeedWebViewPool.keptView ?: return
    val window = LocalWindowInfo.current.containerSize
    key(view) {
        AndroidView(
            factory = { context ->
                adoptFeedWebView(view, WebViewFactoryParam(context))
                view
            },
            // Window-sized beside the window, taking no room: a page laid out at no size never runs its tasks.
            modifier = Modifier.layout { measurable, _ ->
                val placeable = measurable.measure(Constraints.fixed(window.width, window.height))
                layout(0, 0) { placeable.place(-window.width, 0) }
            },
        )
    }
}
