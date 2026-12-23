package id.homebase.core.ui.screens.feed

import kotlin.test.Test
import kotlin.test.assertEquals

class PostComposeCaptionDraftTest {
    @Test
    fun `an empty list item is no caption`() {
        assertEquals("", captionDraft("- "))
        assertEquals("", captionDraft("1. "))
    }

    @Test
    fun `formatted text is sent as its markdown`() {
        assertEquals("**Second** breakfast", captionDraft("**Second** breakfast"))
    }
}
