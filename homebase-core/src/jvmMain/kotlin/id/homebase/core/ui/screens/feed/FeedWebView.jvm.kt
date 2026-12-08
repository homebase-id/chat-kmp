package id.homebase.core.ui.screens.feed

import io.github.kdroidfilter.webview.web.NativeWebView

internal actual fun enableDomStorage(view: NativeWebView) = Unit

internal actual fun startScriptSupported(): Boolean = false

internal actual fun addStartScript(view: NativeWebView, startScript: FeedStartScript) = Unit
