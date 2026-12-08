package id.homebase.core.util

actual object LinkBrowser {
    actual fun open(url: String, onError: (Throwable) -> Unit) {
        runCatching {
            requireHttpUrl(url)
            BrowserUtils.openSystemBrowser(url, enableClipboardFallback = false)
        }.onFailure(onError)
    }

    actual fun warm(urls: List<String>) = Unit
}
