package id.homebase.core.ui.screens.feed

import kotlin.test.Test
import kotlin.test.assertTrue

class InPageNavigationTest {
    @Test
    fun theUrlStaysOneStringLiteral() {
        val script = inPageNavigation("https://frodo.example.com/apps/feed/read/a/b/it's-\"x\"\\'); alert(1); //")
        assertTrue("""history.replaceState(null, '', "https://frodo.example.com/apps/feed/read/a/b/it's-\"x\"\\'); alert(1); //");""" in script)
    }

    @Test
    fun aPageAlreadyAtTheUrlIsLeftAlone() {
        val script = inPageNavigation("https://frodo.example.com/apps/feed/read/a/b/c")
        assertTrue(script.startsWith("""if (location.href !== "https://frodo.example.com/apps/feed/read/a/b/c") {"""))
    }
}
