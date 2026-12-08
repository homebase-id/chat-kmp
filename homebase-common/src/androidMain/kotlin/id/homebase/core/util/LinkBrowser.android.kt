package id.homebase.core.util

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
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
        runCatching { customTabsBrowser(ActivityProvider.requireApplicationContext()) }.getOrNull()
    }
    private var bindTried = false
    private var session: CustomTabsSession? = null
    private var wanted: List<String> = emptyList()

    actual fun open(url: String, onError: (Throwable) -> Unit) {
        runCatching {
            requireHttpUrl(url)
            if (browser == null) return InAppBrowser.open(url, onError)
            // From the Activity, without FLAG_ACTIVITY_NEW_TASK, so the tab joins the app's task.
            val activity = checkNotNull(ActivityProvider.getActivity()) { "No activity to open $url from" }
            val builder = session?.let { CustomTabsIntent.Builder(it) } ?: CustomTabsIntent.Builder()
            // Pinned to the browser either way: an app that claims the link must not win only while unbound.
            val tab = builder.setColorScheme(CustomTabsIntent.COLOR_SCHEME_SYSTEM).setShowTitle(true).build()
                .apply { intent.setPackage(browser) }
            try {
                tab.launchUrl(activity, url.toUri())
            } catch (_: ActivityNotFoundException) {
                InAppBrowser.open(url, onError)
            }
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
            val context = ActivityProvider.requireApplicationContext()
            CustomTabsClient.bindCustomTabsService(
                context,
                browser,
                object : CustomTabsServiceConnection() {
                    override fun onCustomTabsServiceConnected(name: ComponentName, client: CustomTabsClient) {
                        client.warmup(0)
                        session = client.newSession(null)?.also(::mayLaunch)
                    }

                    // The system reconnects this binding itself after a crash; binding again would leak one.
                    override fun onServiceDisconnected(name: ComponentName) {
                        session = null
                    }

                    // After an update or force-stop it doesn't: let the next warm() bind afresh.
                    override fun onBindingDied(name: ComponentName) {
                        session = null
                        runCatching { context.unbindService(this) }
                        bindTried = false
                    }
                },
            )
        }.onFailure { Logger.w(it, tag = TAG) { "Couldn't bind the Custom Tabs service" } }
    }

    // Low confidence only (no leading URL): the browser may preconnect but not prerender a page with the
    // user's cookies just because the card scrolled past.
    private fun mayLaunch(session: CustomTabsSession) {
        val likely = wanted.map { bundleOf(CustomTabsService.KEY_URL to it.toUri()) }
        runCatching { session.mayLaunchUrl(null, null, likely) }
            .onFailure { Logger.w(it, tag = TAG) { "mayLaunchUrl failed" } }
    }

    // The default browser when it offers Custom Tabs, else any installed browser that does.
    private fun customTabsBrowser(context: Context): String? {
        val providers = context.packageManager
            .queryIntentServices(Intent(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION), 0)
            .map { it.serviceInfo.packageName }
        return CustomTabsClient.getPackageName(context, providers)
    }

    private const val TAG = "LinkBrowser"
}
