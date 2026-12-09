package id.homebase.core.ui.screens.vault

import id.homebase.core.clipboard.platformFileFromPath
import id.homebase.core.share.ShareCacheStorage
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.SharedContentDescriptor
import id.homebase.core.share.SharedContentType
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaultShareFlowStateTest {
    private val storage = ShareCacheStorage()
    private val processor = ShareContentProcessor(storage)
    private val state = VaultShareFlowState(processor)

    @AfterTest
    fun tearDown() = storage.clearSharedContent()

    private fun stagedDraft(shareId: String): Pair<VaultShareDraft, File> {
        val name = "$shareId/0/a.jpg"
        val file = File(processor.resolveFilePath(name)).apply { parentFile.mkdirs(); writeText("x") }
        val share = SharedContentDescriptor(contentType = SharedContentType.FILE, fileNames = listOf(name), mimeTypes = listOf("image/jpeg"))
        return VaultShareDraft(listOf(platformFileFromPath(file.path)), emptyList(), share) to file
    }

    @Test
    fun consumeReturnsTheDraftOnceAndKeepsItsFiles() {
        val (draft, file) = stagedDraft("vault-a")
        state.setDraft(draft)
        assertEquals(draft, state.consume())
        assertNull(state.consume())
        assertTrue(file.exists())
    }

    @Test
    fun aDraftNobodyTookHasItsShareCleanedUp() {
        val (first, firstFile) = stagedDraft("vault-a")
        val (second, secondFile) = stagedDraft("vault-b")
        state.setDraft(first)
        state.setDraft(second)
        assertFalse(firstFile.exists(), "a replaced draft's files go")
        state.clear()
        assertFalse(secondFile.exists(), "a cleared draft's files go")
    }
}
