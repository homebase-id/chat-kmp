package id.homebase.core.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay

/**
 * Opens a web link the user tapped in a card, in the app where the platform has an in-app browser, and warms
 * that browser for the links on screen so the tap opens fast.
 *
 * - Android: a Custom Tab of the default browser, or of any installed one that offers Custom Tabs, in the
 *   app's task; [InAppBrowser] when none does. [warm] is `warmup` + a low-confidence `mayLaunchUrl`
 *   (preconnect, never a prerender).
 * - iOS: `SFSafariViewController`. [warm] is `prewarmConnections(to:)`.
 * - Desktop/web: the system browser / a new tab. [warm] does nothing: no API reaches another browser.
 *
 * Not [InAppBrowser]: its Android WebView guarantees sign-up's return path but can't be warmed.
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
    private val cards = mutableMapOf<String, Int>()
    private var warmed = emptyList<String>()

    fun show(url: String) {
        cards[url] = (cards[url] ?: 0) + 1
        shown.remove(url)
        shown.addFirst(url)
        push()
    }

    fun hide(url: String) {
        val left = (cards[url] ?: return) - 1
        if (left > 0) return cards.set(url, left)
        cards.remove(url)
        shown.remove(url)
        push()
    }

    private fun push() {
        val top = shown.take(MAX_WARM_LINKS)
        if (top != warmed) warm(top).also { warmed = top }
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
