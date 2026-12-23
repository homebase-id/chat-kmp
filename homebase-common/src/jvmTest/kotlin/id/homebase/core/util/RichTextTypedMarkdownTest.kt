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
}
