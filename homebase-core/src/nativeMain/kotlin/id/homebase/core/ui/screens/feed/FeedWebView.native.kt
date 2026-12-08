package id.homebase.core.ui.screens.feed

import io.github.kdroidfilter.webview.web.NativeWebView
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime

internal actual fun enableDomStorage(view: NativeWebView) = Unit

internal actual fun startScriptSupported(): Boolean = true

// WKUserScript has no origin filter, so the script checks location.origin itself; main frame only.
internal actual fun addStartScript(view: NativeWebView, startScript: FeedStartScript) {
    view.configuration.userContentController.addUserScript(
        WKUserScript(
            source = startScript.script,
            injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart,
            forMainFrameOnly = true,
        )
    )
}
