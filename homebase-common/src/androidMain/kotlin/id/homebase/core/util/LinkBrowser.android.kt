package id.homebase.core.util

import android.content.ComponentName
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsService
import androidx.browser.customtabs.CustomTabsServiceConnection
import androidx.browser.customtabs.CustomTabsSession
import androidx.core.net.toUri
import androidx.core.os.bundleOf
import co.touchlab.kermit.Logger
import id.homebase.api.ActivityProvider

actual object LinkBrowser {
    private val browser: String? by lazy {
        runCatching { CustomTabsClient.getPackageName(ActivityProvider.requireApplicationContext(), null) }.getOrNull()
    }
    private var bindTried = false
    private var session: CustomTabsSession? = null
    private var wanted: List<String> = emptyList()

    actual fun open(url: String, onError: (Throwable) -> Unit) {
        runCatching {
            requireHttpUrl(url)
            if (browser == null) return InAppBrowser.open(url, onError)
            // From the Activity, without FLAG_ACTIVITY_NEW_TASK, so the tab joins the app's task (#1089).
            val activity = checkNotNull(ActivityProvider.getActivity()) { "No activity to open $url from" }
            val builder = session?.let { CustomTabsIntent.Builder(it) } ?: CustomTabsIntent.Builder()
            // Pinned to the browser either way: an app that claims the link must not win only while unbound.
            builder.setColorScheme(CustomTabsIntent.COLOR_SCHEME_SYSTEM).setShowTitle(true).build()
                .apply { intent.setPackage(browser) }
                .launchUrl(activity, url.toUri())
        }.onFailure(onError)
    }

    actual fun warm(urls: List<String>) {
        wanted = urls.take(MAX_WARM_LINKS).filter(::isHttpUrl)
        session?.let { return mayLaunch(it) }
        if (wanted.isNotEmpty() && !bindTried) bind()
    }

    private fun bind() {
        bindTried = true
        val browser = browser ?: return
        runCatching {
            CustomTabsClient.bindCustomTabsService(
                ActivityProvider.requireApplicationContext(),
                browser,
                object : CustomTabsServiceConnection() {
                    override fun onCustomTabsServiceConnected(name: ComponentName, client: CustomTabsClient) {
                        client.warmup(0)
                        session = client.newSession(null)?.also(::mayLaunch)
                    }

                    // The system reconnects this binding itself; binding again would leak one per browser restart.
                    override fun onServiceDisconnected(name: ComponentName) {
                        session = null
                    }
                },
            )
        }.onFailure { Logger.w(it, tag = TAG) { "Couldn't bind the Custom Tabs service" } }
    }

    private fun mayLaunch(session: CustomTabsSession) {
        val others = wanted.drop(1).map { bundleOf(CustomTabsService.KEY_URL to it.toUri()) }
        runCatching { session.mayLaunchUrl(wanted.firstOrNull()?.toUri(), null, others) }
            .onFailure { Logger.w(it, tag = TAG) { "mayLaunchUrl failed" } }
    }

    private const val TAG = "LinkBrowser"
}
