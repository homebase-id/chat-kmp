package id.homebase.core.ui.screens.filesync

import id.homebase.core.filesync.FilesyncProtocol
import id.homebase.core.filesync.FilesyncRoleFolder
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.uuid.Uuid

class FilesyncSpecialFoldersTest {

    private fun folder(nodeId: Uuid, name: String, parentId: Uuid = FilesyncProtocol.RootNodeId) =
        FilesyncNode(nodeId, parentId, isFolder = true, name = name, modifiedMs = null, sizeBytes = null)

    private fun file(parentId: Uuid) =
        FilesyncNode(Uuid.random(), parentId, isFolder = false, name = "a.txt", modifiedMs = null, sizeBytes = 1)

    private val documents = folder(FilesyncRoleFolder.Documents.nodeId, "Documents")
    private val pictures = folder(FilesyncRoleFolder.Pictures.nodeId, "Pictures")
    private val desktops = folder(FilesyncProtocol.DesktopsNodeId, "Desktops")
    private val plain = folder(Uuid.random(), "Documents")

    private fun listing(vararg nodes: FilesyncNode) = FilesyncNodes(nodes.associateBy { it.nodeId }, emptyMap())

    @Test
    fun theRoleFoldersAndDesktopsAreSpecialAndPinnedToldApartByIdNotName() {
        listOf(documents, pictures, desktops).forEach {
            assertTrue(it.isSpecial, it.name)
            assertFalse(it.movable, it.name)
        }
        assertFalse(plain.isSpecial)
        assertTrue(plain.movable)
        assertFalse(folder(FilesyncProtocol.RecoveredFilesNodeId, "Recovered files").isSpecial)
    }

    @Test
    fun onlyTheSpecialFoldersHoldingSomethingAreKept() = runTest {
        var asked: List<Uuid>? = null
        val kept = specialFoldersInUse(listOf(documents, pictures, desktops, plain)) { ids ->
            asked = ids
            listing(file(documents.nodeId), folder(Uuid.random(), "Laptop", parentId = desktops.nodeId))
        }
        assertEquals(listOf(documents, desktops), kept)
        assertEquals(listOf(documents.nodeId, pictures.nodeId, desktops.nodeId), asked)
    }

    @Test
    fun withNoSpecialFolderNothingIsListed() = runTest {
        assertEquals(emptyList(), specialFoldersInUse(listOf(plain, file(plain.nodeId))) { fail("listed $it") })
    }
}
