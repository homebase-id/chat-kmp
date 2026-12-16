package id.homebase.core.ui.screens.vault

import id.homebase.core.clipboard.platformFileFromPath
import id.homebase.core.share.ShareCacheStorage
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.ShareDraft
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

    private fun stagedDraft(shareId: String): Triple<List<VaultSharedFile>, SharedContentDescriptor, File> {
        val name = "$shareId/0/a.jpg"
        val file = File(processor.resolveFilePath(name)).apply { parentFile.mkdirs(); writeText("x") }
        val share = SharedContentDescriptor(contentType = SharedContentType.FILE, fileNames = listOf(name), mimeTypes = listOf("image/jpeg"))
        return Triple(listOf(VaultSharedFile(platformFileFromPath(file.path), isImage = true)), share, file)
    }

    @Test
    fun consumeReturnsTheDraftOnceAndKeepsItsFiles() {
        val (files, share, file) = stagedDraft("vault-a")
        state.setDraft(files, share)
        assertEquals(ShareDraft.Draft(files, share), state.consume())
        assertNull(state.consume())
        assertTrue(file.exists())
    }

    @Test
    fun aDraftNobodyTookHasItsShareCleanedUp() {
        val (first, firstShare, firstFile) = stagedDraft("vault-a")
        val (second, secondShare, secondFile) = stagedDraft("vault-b")
        state.setDraft(first, firstShare)
        state.setDraft(second, secondShare)
        assertFalse(firstFile.exists(), "a replaced draft's files go")
        state.clear()
        assertFalse(secondFile.exists(), "a cleared draft's files go")
    }
}
