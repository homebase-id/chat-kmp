package id.homebase.core.util

import kotlin.test.Test
import kotlin.test.assertEquals

class InAppBrowserContractTest {

    @Test
    fun nonHttpUrlGoesToOnErrorAndNothingIsThrown() {
        for (url in listOf("mailto:abuse@example.com", "tel:+14155550123", "example.com/report", "")) {
            var errors = 0
            InAppBrowser.open(url) { errors++ }
            assertEquals(1, errors, url)
        }
    }
}
