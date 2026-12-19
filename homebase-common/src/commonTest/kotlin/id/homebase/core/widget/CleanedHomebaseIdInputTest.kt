package id.homebase.core.widget

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CleanedHomebaseIdInputTest {

    @Test
    fun cleanTextIsKeptAsTyped() {
        for (text in listOf("frodo.", "frodo.dotyou.cloud", "frodo ", "frodo dotyou", "frodo-", "")) {
            assertNull(cleanedHomebaseIdInput(text), "\"$text\" must reach the field unchanged")
        }
    }

    @Test
    fun uncleanTextIsCleanedAndSpaceEncoded() {
        assertEquals("frodo dotyou", cleanedHomebaseIdInput("Frodo.DotYou"))
        assertEquals("frodo dotyou", cleanedHomebaseIdInput("frodo..dotyou"))
        assertEquals("frodo dotyou cloud", cleanedHomebaseIdInput("https://frodo.dotyou.cloud/"))
        assertEquals("frodo ", cleanedHomebaseIdInput("frodo. "))
    }
}
