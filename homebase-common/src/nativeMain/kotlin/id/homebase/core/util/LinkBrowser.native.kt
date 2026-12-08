package id.homebase.core.util

import platform.Foundation.NSURL
import platform.SafariServices.SFSafariViewController
import platform.SafariServices.SFSafariViewControllerPrewarmingToken

actual object LinkBrowser {
    private val tokens = mutableMapOf<String, SFSafariViewControllerPrewarmingToken>()

    actual fun open(url: String, onError: (Throwable) -> Unit) = InAppBrowser.open(url, onError)

    actual fun warm(urls: List<String>) {
        val wanted = urls.filter(::isHttpUrl).take(MAX_WARM_LINKS)
        (tokens.keys - wanted.toSet()).forEach { tokens.remove(it)?.invalidate() }
        for (url in wanted) {
            if (url in tokens) continue
            val nsUrl = NSURL.URLWithString(url) ?: continue
            tokens[url] = SFSafariViewController.prewarmConnectionsToURLs(listOf(nsUrl))
        }
    }
}
