package id.homebase.core.util

import kotlinx.browser.window

actual object LinkBrowser {
    actual fun open(url: String, onError: (Throwable) -> Unit) {
        runCatching {
            requireHttpUrl(url)
            // Someone else's page: it must not be able to navigate this tab through window.opener.
            val tab = window.open(url, "_blank") ?: error("The browser blocked opening $url")
            tab.opener = null
        }.onFailure(onError)
    }

    actual fun warm(urls: List<String>) = Unit
}
