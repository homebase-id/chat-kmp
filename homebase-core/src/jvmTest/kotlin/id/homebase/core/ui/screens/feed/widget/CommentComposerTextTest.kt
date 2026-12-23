package id.homebase.core.ui.screens.feed.widget

import androidx.compose.ui.text.TextRange
import com.mohamedrejeb.richeditor.model.RichTextState
import id.homebase.api.common.OdinId
import id.homebase.core.util.pasteText
import id.homebase.core.util.programmaticBackspace
import id.homebase.core.util.toMessageMarkdown
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CommentComposerTextTest {
    private fun field(text: String, cursor: Int = text.length) =
        RichTextState().apply { setText(text); selection = TextRange(cursor) }

    @Test
    fun insertGoesAtTheCursorAndMovesItPast() {
        val state = field("Nice!", cursor = 4).apply { pasteText("🔥") }
        assertEquals("Nice🔥!", state.annotatedString.text)
        assertEquals(TextRange(6), state.selection)
    }

    @Test
    fun insertReplacesTheSelection() {
        val state = field("Nice!").apply { selection = TextRange(0, 4); pasteText("🔥") }
        assertEquals("🔥!", state.annotatedString.text)
    }

    @Test
    fun backspaceRemovesEmojiSequencesWhole() {
        for (glyph in listOf("🔥", "❤️", "👍🏽", "👨‍👩‍👧", "🏳️‍🌈")) {
            assertEquals("a", field("a$glyph").apply { programmaticBackspace() }.annotatedString.text, glyph)
        }
    }

    @Test
    fun prefillMentionPutsTheMentionFirstWithTheCursorAtTheEnd() {
        val state = field("nice", cursor = 2)
        assertTrue(state.prefillMention(OdinId("frodo.example.com")))
        assertEquals("@frodo.example.com nice", state.annotatedString.text)
        assertEquals(TextRange(23), state.selection)
    }

    @Test
    fun prefillMentionDoesNotRepeatAMentionAlreadyTyped() {
        val state = field("hi @Frodo.example.com there")
        assertFalse(state.prefillMention(OdinId("frodo.example.com")))
        assertEquals("hi @Frodo.example.com there", state.annotatedString.text)
    }

    @Test
    fun removeLeadingTakesTheMentionBackOutAndKeepsWhatWasTypedAfterIt() {
        val state = field("@frodo.example.com nice").apply { removeLeading("@frodo.example.com ") }
        assertEquals("nice", state.annotatedString.text)
        assertEquals(TextRange(4), state.selection)
    }

    @Test
    fun removeLeadingLeavesTheTextAloneWhenTheUserEditedTheMention() {
        val state = field("@frodo nice").apply { removeLeading("@frodo.example.com ") }
        assertEquals("@frodo nice", state.annotatedString.text)
    }

    @Test
    fun backspaceDeletesASelectionThatStartsTheText() {
        val state = field("Nice!").apply { selection = TextRange(0, 4); programmaticBackspace() }
        assertEquals("!", state.annotatedString.text)
    }

    @Test
    fun aReplyMentionKeepsTheDraftsLines() {
        val state = field("line one\nline two")
        state.prefillMention(OdinId("frodo.example.com"))
        assertEquals("@frodo.example.com line one\nline two", state.toMessageMarkdown())
        state.removeLeading("@frodo.example.com ")
        assertEquals("line one\nline two", state.toMessageMarkdown())
    }
}
