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

    @Test
    fun specialAndPinnedByIdNotName() {
        listOf(documents, pictures, desktops).forEach {
            assertTrue(it.isSpecial, it.name)
            assertFalse(it.movable, it.name)
        }
        assertFalse(plain.isSpecial)
        assertTrue(plain.movable)
        assertFalse(folder(FilesyncProtocol.RecoveredFilesNodeId, "Recovered files").isSpecial)
    }

    @Test
    fun aSpecialFolderBelowTheTopMayMoveBack() {
        val moved = folder(FilesyncProtocol.DesktopsNodeId, "Desktops", parentId = Uuid.random())
        assertTrue(moved.isSpecial)
        assertTrue(moved.movable)
    }

    @Test
    fun aComputersDesktopIsSpecialWhereItIsAndNeverMoves() {
        val laptop = folder(Uuid.random(), "Laptop", parentId = FilesyncProtocol.DesktopsNodeId)
        assertTrue(laptop.isSpecial)
        assertFalse(laptop.movable)
        assertFalse(laptop.isTopFolder)
        assertFalse(file(FilesyncProtocol.DesktopsNodeId).isSpecial, "a file in Desktops is an ordinary file")
        val strayed = folder(FilesyncRoleFolder.Music.nodeId, "Music", parentId = FilesyncProtocol.DesktopsNodeId)
        assertFalse(strayed.isComputerDesktop, "a role folder moved into Desktops is still a role folder")
        assertTrue(strayed.movable, "and may go back to the top")
    }

    @Test
    fun onlyTheSpecialFoldersHoldingSomethingAreKept() = runTest {
        val holding = setOf(documents.nodeId, desktops.nodeId, plain.nodeId)
        val asked = mutableListOf<Uuid>()
        val check = specialFoldersInUse(listOf(documents, pictures, desktops, plain), find = { listOf(documents, pictures, desktops) }) { ids ->
            asked += ids
            ids.filterTo(mutableSetOf()) { it in holding }
        }
        assertEquals(listOf(documents, desktops), check.folders)
        assertEquals(listOf(pictures, plain), check.rest, "the rest of the selection may go")
        assertEquals(listOf(documents.nodeId, pictures.nodeId, desktops.nodeId), asked)
    }

    @Test
    fun aComputersDesktopHoldingSomethingIsKept() = runTest {
        val laptop = folder(Uuid.random(), "Laptop", parentId = FilesyncProtocol.DesktopsNodeId)
        val empty = folder(Uuid.random(), "Old PC", parentId = FilesyncProtocol.DesktopsNodeId)
        val check = specialFoldersInUse(listOf(laptop, empty), find = { fail("found $it") }) { setOf(laptop.nodeId) }
        assertEquals(listOf(laptop), check.folders)
        assertEquals(listOf(empty), check.rest)
    }

    @Test
    fun aSpecialFolderDeepInsideASelectedFolderIsFoundAndTheSelectedFolderStays() = runTest {
        val old = folder(Uuid.random(), "Old stuff")
        val middle = folder(Uuid.random(), "2019", parentId = old.nodeId)
        val nested = folder(FilesyncProtocol.DesktopsNodeId, "Desktops", parentId = middle.nodeId)
        val live = listOf(documents, nested, middle, old).associateBy { it.nodeId }
        val check = specialFoldersInUse(listOf(old, plain), find = { ids -> ids.mapNotNull { live[it] } }) { ids -> ids.toSet() }
        assertEquals(listOf(nested), check.folders)
        assertEquals(listOf(plain), check.rest, "the folder it is in stays; the other selected folder may go")
    }

    @Test
    fun specialFoldersAtTheTopAreNotInsideAPlainFolder() = runTest {
        val check = specialFoldersInUse(listOf(plain), find = { listOf(documents, desktops) }) { fail("asked about $it") }
        assertEquals(emptyList(), check.folders)
        assertEquals(listOf(plain), check.rest)
    }

    @Test
    fun filesAloneAskNothing() = runTest {
        assertEquals(emptyList(), specialFoldersInUse(listOf(file(plain.nodeId)), find = { fail("found $it") }) { fail("asked about $it") }.folders)
    }
}
