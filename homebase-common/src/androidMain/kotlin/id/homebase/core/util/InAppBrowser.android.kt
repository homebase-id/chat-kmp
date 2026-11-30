package id.homebase.core.util

import android.content.Intent
import id.homebase.api.ActivityProvider

actual object InAppBrowser {
    actual fun open(url: String, onError: (Throwable) -> Unit) {
        runCatching {
            // Started from the Activity, without FLAG_ACTIVITY_NEW_TASK, so the browser lands in the
            // app's own task and Back returns here (#1089).
            val activity = checkNotNull(ActivityProvider.getActivity()) { "No activity to open $url from" }
            activity.startActivity(
                Intent(activity, InAppBrowserActivity::class.java)
                    .putExtra(InAppBrowserActivity.EXTRA_URL, url)
            )
        }.onFailure(onError)
    }
}
