package id.homebase.core.ui.screens.card

import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatformTools

actual fun createCardHost(odinId: String): CardHost =
    AndroidCardHost(KoinPlatformTools.defaultContext().get().get<Context>(), cardPageUrl(odinId))

@Composable
actual fun CardHostView(host: CardHost, modifier: Modifier, layoutWidth: Dp?, shape: Shape, visible: Boolean) {
    val cardHost = host as AndroidCardHost
    key(cardHost.webView) {
        AndroidView(
            factory = { activityContext -> cardHost.attach(activityContext) },
            // Compose draws an AndroidView into its own canvas, so the layer's scale reaches the WebView.
            modifier = modifier.laidOutAt(layoutWidth),
            onRelease = { cardHost.detach() },
        )
    }
}

internal class AndroidCardHost(context: Context, pageUrl: String) : CardHostBase(pageUrl) {
    private val appContext = context.applicationContext

    // Lets the pre-created WebView borrow the showing Activity, then drop it so it doesn't leak.
    private val contextWrapper = MutableContextWrapper(appContext)
    private var attachments = 0

    var webView by mutableStateOf(newWebView())
        private set

    init {
        loadPage()
    }

    fun attach(activityContext: Context): WebView {
        attachments++
        contextWrapper.baseContext = activityContext
        // A same-frame swap can run the new factory before the old holder releases the view.
        (webView.parent as? ViewGroup)?.removeView(webView)
        return webView
    }

    fun detach() {
        attachments--
        if (attachments == 0) contextWrapper.baseContext = appContext
    }

    override fun loadUrl(url: String) {
        webView.loadUrl(url)
    }

    override fun send(command: CardCommand) {
        webView.evaluateJavascript(command.script(), null)
    }

    override suspend fun snapshot(): ImageBitmap? {
        val view = webView
        if (!view.isAttachedToWindow || view.width == 0 || view.height == 0) return null
        val width = view.width / COVER_DOWNSCALE
        val height = view.height / COVER_DOWNSCALE
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        // Draws the WebView alone, so the chrome floating over it stays out of the cover.
        // draw() skips the parent's scroll translation, so a scrolled page would land scrollY down with a blank band above it.
        view.draw(
            Canvas(bitmap).apply {
                scale(1f / COVER_DOWNSCALE, 1f / COVER_DOWNSCALE)
                translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
            },
        )
        return bitmap.asImageBitmap()
    }

    override fun release() {
        webView.removeJavascriptInterface(JS_BRIDGE_NAME)
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
    }

    private fun newWebView() = WebView(contextWrapper).apply {
        // Without MATCH_PARENT every vh/dvh unit resolves to 0.
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(Color.TRANSPARENT)
        isVerticalScrollBarEnabled = false
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        webViewClient = CardWebViewClient()
        addJavascriptInterface(JsBridge(), JS_BRIDGE_NAME)
    }

    private inner class JsBridge {
        @JavascriptInterface
        fun post(json: String) {
            scope.launch { onBridgeMessage(json) }
        }
    }

    private inner class CardWebViewClient : WebViewClient() {
        // Never called for loadUrl itself, only for what the page or a redirect starts.
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (request.isForMainFrame && request.url.toString() == pageUrl) return false
            onPageError("blocked navigation to ${request.url}")
            return true
        }

        override fun onPageFinished(view: WebView, url: String?) = onMainFrameFinished()

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
            if (!request.isForMainFrame) return
            onMainFrameFailed("HTTP ${errorResponse.statusCode} loading ${request.url}", unsupported = true)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            onMainFrameFailed("${error.description} (${error.errorCode}) loading ${request.url}", unsupported = false)
        }

        // Returning false (the default) takes the whole app down with the renderer.
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            onPageError("renderer gone crashed=${detail.didCrash()}")
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
            webView = newWebView()
            loadPage()
            return true
        }
    }

    private companion object {
        const val JS_BRIDGE_NAME = "homebaseCardHost"
        const val COVER_DOWNSCALE = 2
    }
}

@Composable
actual fun AboveCard(modifier: Modifier, content: @Composable () -> Unit) = InlineAboveCard(modifier, content)

internal actual val chromeFloatsOverCard: Boolean = true
