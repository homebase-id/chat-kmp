package id.homebase.core.ui.screens.feed

import androidx.compose.runtime.Composable
import io.github.kdroidfilter.webview.web.NativeWebView
import io.github.kdroidfilter.webview.web.WebViewFactoryParam
import io.github.kdroidfilter.webview.web.defaultWebViewFactory

internal actual fun enableDomStorage(view: NativeWebView) = Unit

actual fun feedStartScriptSupported(): Boolean = false

internal actual fun addStartScript(view: NativeWebView, startScript: FeedStartScript) = StartScriptRegistration {}

internal actual val feedWebViewReusable: Boolean = false

internal actual val feedWebViewTakesNewBackground: Boolean = false

internal actual fun newFeedWebView(param: WebViewFactoryParam): NativeWebView = defaultWebViewFactory(param)

internal actual fun adoptFeedWebView(view: NativeWebView, param: WebViewFactoryParam) = Unit

internal actual fun createSpareFeedWebView(onCreated: (NativeWebView) -> Unit) = Unit

internal actual fun loadFeedWebView(view: NativeWebView, url: String) = Unit

internal actual fun runInFeedWebView(view: NativeWebView, script: String) = Unit

internal actual fun parkFeedWebView(view: NativeWebView, onBroken: () -> Unit) = Unit

// The library disposes of a desktop view itself.
internal actual fun destroyFeedWebView(view: NativeWebView) = Unit

@Composable
actual fun KeptFeedWebViewAnchor() = Unit
