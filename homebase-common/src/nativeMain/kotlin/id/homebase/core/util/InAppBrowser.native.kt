package id.homebase.core.util

import platform.Foundation.NSURL
import platform.SafariServices.SFSafariViewController

actual object InAppBrowser {
    actual fun open(url: String, onError: (Throwable) -> Unit) {
        runCatching {
            val nsUrl = checkNotNull(NSURL.URLWithString(url)) { "Not a URL: $url" }
            val presenter = checkNotNull(topViewController()) { "No view controller to open $url from" }
            presenter.presentViewController(
                SFSafariViewController(uRL = nsUrl),
                animated = true,
                completion = null,
            )
        }.onFailure(onError)
    }
}
