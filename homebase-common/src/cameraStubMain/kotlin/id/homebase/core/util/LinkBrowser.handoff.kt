package id.homebase.core.util

// Desktop and web hand links to the system browser, which nothing here can warm.
actual object LinkBrowser {
    actual fun open(url: String, onError: (Throwable) -> Unit) = InAppBrowser.open(url, onError)
    actual fun warm(urls: List<String>) = Unit
}
