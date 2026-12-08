package id.homebase.core.ui.screens.feed

import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.kdroidfilter.webview.web.NativeWebView

internal actual fun enableDomStorage(view: NativeWebView) {
    view.settings.domStorageEnabled = true
}

internal actual fun startScriptSupported(): Boolean =
    WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

internal actual fun addStartScript(view: NativeWebView, startScript: FeedStartScript) {
    WebViewCompat.addDocumentStartJavaScript(view, startScript.script, setOf(startScript.origin))
}
