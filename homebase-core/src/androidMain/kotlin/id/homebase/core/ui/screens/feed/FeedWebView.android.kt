package id.homebase.core.ui.screens.feed

import android.content.Context
import android.content.MutableContextWrapper
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewStartUpConfig
import co.touchlab.kermit.Logger
import io.github.kdroidfilter.webview.web.NativeWebView
import io.github.kdroidfilter.webview.web.WebViewFactoryParam
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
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
// Lint enforces this androidx marker; kotlinc, not knowing it, calls the opt-in useless.
@Suppress("OPT_IN_ARGUMENT_IS_NOT_MARKER")
@OptIn(WebViewCompat.ExperimentalAsyncStartUp::class)
internal actual fun createSpareFeedWebView(onCreated: (NativeWebView?) -> Unit) {
    val context = appContext
    val failed = AtomicBoolean(false)
    // A missing or updating WebView package throws here, on a pool thread that would take the app down.
    val startUp = Executor { task ->
        Dispatchers.IO.asExecutor().execute {
            try {
                task.run()
            } catch (e: Exception) {
                Logger.w(e, tag = "FeedWebView") { "WebView failed to start; no page is kept" }
                if (failed.compareAndSet(false, true)) Handler(Looper.getMainLooper()).post { onCreated(null) }
            }
        }
    }
    WebViewCompat.startUpWebView(context, WebViewStartUpConfig.Builder(startUp).build()) {
        if (failed.get()) return@startUpWebView
        // Off by default; the library turns it on only for the views it creates.
        val view = KeepableWebView(MutableContextWrapper(context)).apply {
            settings.javaScriptEnabled = true
            // Laid out at the screen's size, as it will show: else the page relays out on the open.
            val screen = context.resources.displayMetrics
            measure(exactly(screen.widthPixels), exactly(screen.heightPixels))
            layout(0, 0, screen.widthPixels, screen.heightPixels)
        }
        onCreated(view)
    }
}

private fun exactly(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)

internal actual fun loadFeedWebView(view: NativeWebView, url: String) = view.loadUrl(url)

internal actual fun runInFeedWebView(view: NativeWebView, script: String) = view.evaluateJavascript(script, null)

internal actual fun parkFeedWebView(view: NativeWebView, onPageFinished: (String) -> Unit, onBroken: () -> Unit) {
    (view.parent as? ViewGroup)?.removeView(view)
    (view.context as MutableContextWrapper).baseContext = appContext
    view.webChromeClient = null
    view.webViewClient = object : WebViewClient() {
        override fun onPageFinished(view: WebView, url: String) = onPageFinished(url)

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
