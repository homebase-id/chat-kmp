package id.homebase.core.util

import android.content.Intent
import android.webkit.WebView
import id.homebase.api.ActivityProvider

actual object InAppBrowser {
    actual fun open(url: String, onError: (Throwable) -> Unit) {
        runCatching {
            requireHttpUrl(url)
            checkNotNull(WebView.getCurrentWebViewPackage()) { "No WebView provider to open $url in" }
            // Started from the Activity, without FLAG_ACTIVITY_NEW_TASK, so the browser lands in the
            // app's own task and Back returns here.
            val activity = checkNotNull(ActivityProvider.getActivity()) { "No activity to open $url from" }
            activity.startActivity(
                Intent(activity, InAppBrowserActivity::class.java)
                    .putExtra(InAppBrowserActivity.EXTRA_URL, url)
            )
        }.onFailure(onError)
    }
}
