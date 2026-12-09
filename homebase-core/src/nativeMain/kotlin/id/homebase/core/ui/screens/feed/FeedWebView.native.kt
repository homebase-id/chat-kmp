package id.homebase.core.ui.screens.feed

import io.github.kdroidfilter.webview.web.NativeWebView
import io.github.kdroidfilter.webview.web.WebViewFactoryParam
import io.github.kdroidfilter.webview.web.defaultWebViewFactory
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.UIKit.UIScreen
import platform.darwin.NSObject

internal actual fun enableDomStorage(view: NativeWebView) = Unit

actual fun feedStartScriptSupported(): Boolean = true

// WKUserScript has no origin filter, so the script checks location.origin itself.
internal actual fun addStartScript(view: NativeWebView, startScript: FeedStartScript): StartScriptRegistration {
    val scripts = view.configuration.userContentController
    scripts.addUserScript(
        WKUserScript(
            source = startScript.script,
            injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart,
            forMainFrameOnly = false,
        )
    )
    // ponytail: WebKit can't remove one script; ours is the view's only one. Track scripts if that changes.
    return StartScriptRegistration(scripts::removeAllUserScripts)
}

internal actual val feedWebViewReusable: Boolean = true


internal actual fun newFeedWebView(param: WebViewFactoryParam): NativeWebView = defaultWebViewFactory(param)

internal actual fun adoptFeedWebView(view: NativeWebView, param: WebViewFactoryParam) {
    keptDelegates.remove(view)
    view.navigationDelegate = null
    view.removeFromSuperview()
}

// At the screen's size, as it will show: else the page relays out on the open.
@OptIn(ExperimentalForeignApi::class)
internal actual fun createSpareFeedWebView(onCreated: (NativeWebView?) -> Unit) =
    onCreated(WKWebView(frame = UIScreen.mainScreen.bounds, configuration = WKWebViewConfiguration()))

internal actual fun loadFeedWebView(view: NativeWebView, url: String) {
    val nsUrl = NSURL.URLWithString(url) ?: return
    view.loadRequest(NSURLRequest.requestWithURL(nsUrl))
}

internal actual fun runInFeedWebView(view: NativeWebView, script: String) = view.evaluateJavaScript(script, null)

// The delegate is weak in WebKit, so the view's own entry keeps it alive while the view is kept.
private val keptDelegates = mutableMapOf<NativeWebView, KeptPageDelegate>()

internal actual fun parkFeedWebView(view: NativeWebView, onPageFinished: (String) -> Unit, onBroken: () -> Unit) {
    view.removeFromSuperview()
    val delegate = KeptPageDelegate(onPageFinished, onBroken)
    keptDelegates[view] = delegate
    view.navigationDelegate = delegate
}

internal actual fun destroyFeedWebView(view: NativeWebView) {
    keptDelegates.remove(view)
    view.navigationDelegate = null
    view.stopLoading()
    view.removeFromSuperview()
}

private class KeptPageDelegate(
    private val onPageFinished: (String) -> Unit,
    private val onBroken: () -> Unit,
) : NSObject(), WKNavigationDelegateProtocol {
    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) =
        onPageFinished(webView.URL?.absoluteString.orEmpty())

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFailProvisionalNavigation: WKNavigation?, withError: NSError) = onBroken()

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFailNavigation: WKNavigation?, withError: NSError) = onBroken()

    override fun webViewWebContentProcessDidTerminate(webView: WKWebView) = onBroken()
}
