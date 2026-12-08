package id.homebase.core.ui.screens.feed

import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.kdroidfilter.webview.web.NativeWebView

internal actual fun enableDomStorage(view: NativeWebView) {
    view.settings.domStorageEnabled = true
}

actual fun feedStartScriptSupported(): Boolean =
    WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

internal actual fun addStartScript(view: NativeWebView, startScript: FeedStartScript): StartScriptRegistration {
    val handler = WebViewCompat.addDocumentStartJavaScript(view, startScript.script, setOf(startScript.origin))
    return StartScriptRegistration(handler::remove)
}
