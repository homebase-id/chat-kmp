package id.homebase.core.ui.screens.vault

import id.homebase.core.clipboard.platformFileFromPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VaultShareFlowStateTest {
    private val file = platformFileFromPath("/tmp/a.jpg")

    @Test
    fun emptyDraftIsNotKept() {
        val state = VaultShareFlowState()
        state.setDraft(VaultShareDraft(emptyList(), emptyList()))
        assertNull(state.pending.value)
    }

    @Test
    fun consumeReturnsTheDraftOnce() {
        val state = VaultShareFlowState()
        state.setDraft(VaultShareDraft(listOf(file), emptyList()))
        assertEquals(1, state.consume()?.images?.size)
        assertNull(state.consume())
    }
}
