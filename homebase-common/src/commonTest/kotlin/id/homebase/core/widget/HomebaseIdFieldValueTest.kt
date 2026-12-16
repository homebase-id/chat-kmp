package id.homebase.core.widget

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class HomebaseIdFieldValueTest {

    private fun typed(text: String) = TextFieldValue(text, TextRange(text.length))

    @Test
    fun cleanTextIsKeptAsTyped() {
        for (text in listOf("frodo.", "frodo.dotyou.cloud", "frodo ", "frodo dotyou", "frodo-", "")) {
            val incoming = typed(text)
            assertSame(incoming, homebaseIdFieldValue(incoming), "\"$text\" must reach the field unchanged")
        }
    }

    @Test
    fun uncleanTextIsCleanedAndSpaceEncoded() {
        assertEquals("frodo dotyou", homebaseIdFieldValue(typed("Frodo.DotYou")).text)
        assertEquals("frodo dotyou", homebaseIdFieldValue(typed("frodo..dotyou")).text)
        assertEquals("frodo dotyou cloud", homebaseIdFieldValue(typed("https://frodo.dotyou.cloud/")).text)
        assertEquals("frodo ", homebaseIdFieldValue(typed("frodo. ")).text)
    }
}
