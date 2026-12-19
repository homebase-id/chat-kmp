package id.homebase.core.util

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsService
import androidx.browser.customtabs.CustomTabsServiceConnection
import androidx.browser.customtabs.CustomTabsSession
import androidx.core.net.toUri
import co.touchlab.kermit.Logger
import id.homebase.api.ActivityProvider
import java.util.concurrent.Executors

actual object LinkBrowser {
    private var browserFound = false
    private var browser: String? = null
    private var bindTried = false
    @Volatile private var session: CustomTabsSession? = null
    @Volatile private var wanted: List<String> = emptyList()

    // mayLaunchUrl is a blocking binder call into the browser; it must not hold up a scroll frame.
    private val binderCalls = Executors.newSingleThreadExecutor()

    actual fun open(url: String, onError: (Throwable) -> Unit) {
        runCatching {
            requireHttpUrl(url)
            val browser = browser() ?: return InAppBrowser.open(url, onError)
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
        wanted = urls.filter(::isHttpUrl).take(MAX_WARM_LINKS)
        session?.let { return mayLaunch(it) }
        if (wanted.isNotEmpty() && !bindTried) bind()
    }

    // A lookup that threw (no context yet) is tried again; a lookup that found no browser is kept.
    private fun browser(): String? {
        if (!browserFound) runCatching {
            browser = customTabsBrowser(ActivityProvider.requireApplicationContext())
            browserFound = true
        }
        return browser
    }

    private fun bind() {
        val browser = browser() ?: return
        bindTried = true
        runCatching {
            val context = ActivityProvider.requireApplicationContext()
            val connection = object : CustomTabsServiceConnection() {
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
            }
            // A refused bind is released and not retried: retrying on every warm() would cost each scroll.
            if (!CustomTabsClient.bindCustomTabsService(context, browser, connection)) {
                runCatching { context.unbindService(connection) }
                Logger.w(tag = TAG) { "$browser refused the Custom Tabs binding" }
            }
        }.onFailure { Logger.w(it, tag = TAG) { "Couldn't bind the Custom Tabs service" } }
    }

    // Low confidence only (no leading URL): the browser may preconnect but not prerender a page with the
    // user's cookies just because the card scrolled past.
    private fun mayLaunch(session: CustomTabsSession) {
        val likely = wanted.map { Bundle().apply { putParcelable(CustomTabsService.KEY_URL, it.toUri()) } }
        binderCalls.execute {
            runCatching { session.mayLaunchUrl(null, null, likely) }
                .onSuccess { if (!it) Logger.i(tag = TAG) { "The browser declined mayLaunchUrl" } }
                .onFailure { Logger.w(it, tag = TAG) { "mayLaunchUrl failed" } }
        }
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
