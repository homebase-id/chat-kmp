package id.homebase.core.util

import kotlin.test.Test
import kotlin.test.assertEquals

class LinkBrowserContractTest {

    @Test
    fun nonHttpUrlGoesToOnErrorAndNothingIsThrown() {
        for (url in listOf("mailto:abuse@example.com", "javascript:alert(1)", "example.com/page", "")) {
            var errors = 0
            LinkBrowser.open(url) { errors++ }
            assertEquals(1, errors, url)
        }
    }

    @Test
    fun warmNeverThrows() {
        LinkBrowser.warm(listOf("mailto:abuse@example.com", "", "not a url"))
        LinkBrowser.warm(emptyList())
    }

    @Test
    fun shownLinksAreNewestFirstDedupedAndCapped() {
        val warmed = mutableListOf<List<String>>()
        val links = ShownLinks { warmed += it }
        listOf("a", "b", "c", "d").forEach(links::show)
        assertEquals(listOf("d", "c", "b"), warmed.last())
        links.show("b")
        assertEquals(listOf("b", "d", "c"), warmed.last())
        links.hide("d")
        assertEquals(listOf("b", "c", "a"), warmed.last())
        val calls = warmed.size
        links.hide("never shown")
        assertEquals(calls, warmed.size)
    }
}
