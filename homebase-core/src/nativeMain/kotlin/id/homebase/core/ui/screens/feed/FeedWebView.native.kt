package id.homebase.core.ui.screens.feed

import io.github.kdroidfilter.webview.web.NativeWebView
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime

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
