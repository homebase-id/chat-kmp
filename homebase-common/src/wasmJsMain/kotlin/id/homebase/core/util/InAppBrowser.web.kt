package id.homebase.core.util

import kotlinx.browser.window

actual object InAppBrowser {
    // A plain new tab, not the sign-in popup: the SPA stays loaded in this tab, so the user gets
    // back by switching tabs. A permission's return is posted back by index.html; a data upgrade's isn't.
    actual fun open(url: String, onError: (Throwable) -> Unit) {
        runCatching {
            requireHttpUrl(url)
            window.open(url, "_blank") ?: error("The browser blocked opening $url")
        }.onFailure(onError)
    }
}
