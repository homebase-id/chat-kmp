package id.homebase.core.feed

import id.homebase.core.ui.screens.feed.PostComposeUiState
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PostComposeUiStateTest {

    @Test
    fun emptyCompose_cannotPost() {
        assertFalse(PostComposeUiState().canPost)
        assertFalse(PostComposeUiState(caption = "   ").canPost)
    }

    @Test
    fun text_canPost_unlessAlreadyPosting() {
        assertTrue(PostComposeUiState(caption = "hi").canPost)
        assertFalse(PostComposeUiState(caption = "hi", isPosting = true).canPost)
    }
}
