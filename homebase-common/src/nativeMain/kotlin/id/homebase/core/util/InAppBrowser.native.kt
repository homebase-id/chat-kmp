package id.homebase.core.util

import platform.Foundation.NSURL
import platform.SafariServices.SFSafariViewController

actual object InAppBrowser {
    actual fun open(url: String, onError: (Throwable) -> Unit) {
        // SFSafariViewController raises an NSException, which runCatching can't catch, on a non-http(s) URL.
        val nsUrl = runCatching {
            requireHttpUrl(url)
            checkNotNull(NSURL.URLWithString(url)) { "Not a URL: $url" }
        }.getOrElse { return onError(it) }
        presentWhenMainWindowIsKey(onGiveUp = { onError(IllegalStateException("No window to open $url in")) }) { presenter ->
            presenter.presentViewController(
                SFSafariViewController(uRL = nsUrl),
                animated = true,
                completion = null,
            )
        }
    }
}
