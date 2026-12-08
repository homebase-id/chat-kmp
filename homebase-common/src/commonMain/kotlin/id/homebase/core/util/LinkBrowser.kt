package id.homebase.core.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

/**
 * Opens a web link the user tapped in a card, in the app where the platform has an in-app browser, and warms
 * that browser for the links on screen so the tap opens fast.
 *
 * - Android: a Custom Tab, started from the Activity without `FLAG_ACTIVITY_NEW_TASK` so it sits in the app's
 *   task and Back returns here (#1089). [warm] binds the default browser's Custom Tabs service, calls
 *   `warmup` and `mayLaunchUrl`. With no Custom Tabs browser, the link opens in [InAppBrowser].
 * - iOS: `SFSafariViewController`. [warm] holds `prewarmConnections(to:)` tokens and invalidates the rest.
 * - Desktop/web: the system browser / a new tab, as [InAppBrowser]. [warm] does nothing: no API reaches
 *   another browser's connections or cache.
 *
 * [warm] replaces the previous set: [urls] most likely first, at most [MAX_WARM_LINKS]; empty cancels. It
 * returns at once and never throws. Only http(s) URLs open; anything else goes to `onError`, nothing is thrown.
 */
expect object LinkBrowser {
    fun open(url: String, onError: (Throwable) -> Unit)
    fun warm(urls: List<String>)
}

const val MAX_WARM_LINKS = 3

/** Links on screen, newest first, deduped and capped; each change is handed to [warm]. */
internal class ShownLinks(private val warm: (List<String>) -> Unit) {
    private val shown = ArrayDeque<String>()

    fun show(url: String) {
        shown.remove(url)
        shown.addFirst(url)
        warm(shown.take(MAX_WARM_LINKS))
    }

    fun hide(url: String) {
        if (shown.remove(url)) warm(shown.take(MAX_WARM_LINKS))
    }
}

private val shownLinks = ShownLinks(LinkBrowser::warm)

/** Warms [LinkBrowser] for [url] while this is composed, after a dwell so a fling past it warms nothing. */
@Composable
fun WarmLinkWhileShown(url: String) {
    LaunchedEffect(url) {
        delay(WARM_DWELL_MS)
        shownLinks.show(url)
        try {
            awaitCancellation()
        } finally {
            shownLinks.hide(url)
        }
    }
}

private const val WARM_DWELL_MS = 300L
