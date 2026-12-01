package id.homebase.core.ui.screens.feed.widget

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlin.test.Test
import kotlin.test.assertEquals

class CommentComposerTextTest {
    @Test
    fun insertGoesAtTheCursorAndMovesItPast() {
        val value = TextFieldValue("Nice!", selection = TextRange(4)).insert("🔥")
        assertEquals("Nice🔥!", value.text)
        assertEquals(TextRange(6), value.selection)
    }

    @Test
    fun backspaceRemovesASurrogatePairWhole() {
        val value = TextFieldValue("a🔥", selection = TextRange(3)).backspace()
        assertEquals(TextFieldValue("a", selection = TextRange(1)), value)
    }

    @Test
    fun backspaceRemovesAHeartWithItsVariationSelector() {
        val value = TextFieldValue("a❤️", selection = TextRange(3)).backspace()
        assertEquals("a", value.text)
    }

    @Test
    fun backspaceRemovesSkinToneZwjAndFlagSequencesWhole() {
        for (glyph in listOf("👍🏽", "👨‍👩‍👧", "🏳️‍🌈")) {
            assertEquals("a", TextFieldValue("a$glyph", selection = TextRange(1 + glyph.length)).backspace().text, glyph)
        }
    }
}
