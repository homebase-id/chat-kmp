package id.homebase.core.util

import com.mohamedrejeb.richeditor.model.RichTextState
import kotlin.test.Test
import kotlin.test.assertEquals

class RichTextTypedMarkdownTest {

    @Test
    fun markdownTypedByHandIsSentAsWritten() {
        val typed = "**bold** *italic* ~~gone~~ `code` [site](https://homebase.id)"
        assertEquals(typed, RichTextState().setText(typed).toMessageMarkdown())
    }

    private val blockWithBlankLines = "```\none\n\n\ntwo\n\n\n\nthree\n```"

    @Test
    fun blankLinesTypedInACodeBlockAreSentAsBlankLines() {
        val state = RichTextState()
        blockWithBlankLines.forEach { state.addTextAfterSelection(it.toString()) }
        assertEquals(blockWithBlankLines, state.toMessageMarkdown())
    }

    @Test
    fun blankLinesPastedInACodeBlockAreSentAsBlankLines() {
        assertEquals(blockWithBlankLines, RichTextState().apply { pasteText(blockWithBlankLines) }.toMessageMarkdown())
    }

    @Test
    fun blankLinesInACodeBlockStayBlankWhenTheTextMentionsBr() {
        val typed = "use <br> here\n$blockWithBlankLines"
        assertEquals(typed, RichTextState().setText(typed).toMessageMarkdown())
    }

    @Test
    fun brTypedInACodeBlockIsSentAsWritten() {
        val typed = "```\none\n<br>\ntwo\n```"
        assertEquals(typed, RichTextState().setText(typed).toMessageMarkdown())
    }
}
