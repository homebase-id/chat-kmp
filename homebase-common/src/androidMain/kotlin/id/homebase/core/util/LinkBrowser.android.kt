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
    private var connection: CustomTabsServiceConnection? = null
    private var session: CustomTabsSession? = null
    private var wanted: List<String> = emptyList()

    actual fun open(url: String, onError: (Throwable) -> Unit) {
        runCatching {
            requireHttpUrl(url)
            val activity = checkNotNull(ActivityProvider.getActivity()) { "No activity to open $url from" }
            if (CustomTabsClient.getPackageName(activity, null) == null) return InAppBrowser.open(url, onError)
            val builder = session?.let { CustomTabsIntent.Builder(it) } ?: CustomTabsIntent.Builder()
            builder.setColorScheme(CustomTabsIntent.COLOR_SCHEME_SYSTEM).setShowTitle(true).build()
                .launchUrl(activity, url.toUri())
        }.onFailure(onError)
    }

    actual fun warm(urls: List<String>) {
        wanted = urls.take(MAX_WARM_LINKS).filter(::isHttpUrl)
        val current = session
        if (current != null) return mayLaunch(current)
        if (wanted.isNotEmpty() && connection == null) bind()
    }

    private fun bind() {
        runCatching {
            val context = ActivityProvider.requireApplicationContext()
            val browser = CustomTabsClient.getPackageName(context, null) ?: return
            val newConnection = object : CustomTabsServiceConnection() {
                override fun onCustomTabsServiceConnected(name: ComponentName, client: CustomTabsClient) {
                    client.warmup(0)
                    session = client.newSession(null)?.also(::mayLaunch)
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    session = null
                    connection = null
                }
            }
            if (CustomTabsClient.bindCustomTabsService(context, browser, newConnection)) connection = newConnection
        }.onFailure { Logger.w(it, tag = TAG) { "Couldn't bind the Custom Tabs service" } }
    }

    private fun mayLaunch(session: CustomTabsSession) {
        val first = wanted.firstOrNull()?.toUri()
        val others = wanted.drop(1).map { bundleOf(CustomTabsService.KEY_URL to it.toUri()) }
        runCatching { session.mayLaunchUrl(first, null, others) }
            .onFailure { Logger.w(it, tag = TAG) { "mayLaunchUrl failed" } }
    }

    private const val TAG = "LinkBrowser"
}
