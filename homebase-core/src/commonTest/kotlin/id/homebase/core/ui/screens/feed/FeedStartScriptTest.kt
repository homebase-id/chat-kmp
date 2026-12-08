package id.homebase.core.ui.screens.feed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FeedStartScriptTest {
    @Test
    fun credentialsRunOnlyOnTheFeedsOwnOrigin() {
        val start = feedStartScript("https://Frodo.Example.com/apps/feed/read/x/y/z?q=1", "SECRET")!!
        assertEquals("https://frodo.example.com", start.origin)
        assertEquals("if (location.origin === 'https://frodo.example.com') {\nSECRET\n}", start.script)
    }

    @Test
    fun noStartScriptOffHttps() {
        assertNull(feedStartScript("http://frodo.example.com/apps/feed", "SECRET"))
        assertNull(feedStartScript("about:blank", "SECRET"))
        assertNull(feedStartScript("https://bücher.example/apps/feed", "SECRET"))
    }
}
