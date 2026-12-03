package id.homebase.core.ui.screens.feed.widget

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import id.homebase.api.common.OdinId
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

    @Test
    fun withMentionPrefillsTheMentionAndASpaceWithTheCursorAtTheEnd() {
        val value = TextFieldValue().withMention(OdinId("frodo.example.com"))
        assertEquals(TextFieldValue("@frodo.example.com ", selection = TextRange(19)), value)
    }

    @Test
    fun withMentionKeepsWhatTheUserTypedAfterTheMention() {
        val value = TextFieldValue("nice", selection = TextRange(2)).withMention(OdinId("frodo.example.com"))
        assertEquals(TextFieldValue("@frodo.example.com nice", selection = TextRange(23)), value)
    }

    @Test
    fun withMentionDoesNotRepeatAMentionAlreadyTyped() {
        val typed = TextFieldValue("hi @Frodo.example.com there", selection = TextRange(3))
        assertEquals(typed, typed.withMention(OdinId("frodo.example.com")))
    }

    @Test
    fun withoutPrefixTakesTheMentionBackOutAndKeepsWhatWasTypedAfterIt() {
        val value = TextFieldValue("@frodo.example.com nice").withoutPrefix("@frodo.example.com ")
        assertEquals(TextFieldValue("nice", selection = TextRange(4)), value)
    }

    @Test
    fun withoutPrefixLeavesTheTextAloneWhenTheUserEditedTheMention() {
        val typed = TextFieldValue("@frodo nice", selection = TextRange(2))
        assertEquals(typed, typed.withoutPrefix("@frodo.example.com "))
    }
}
