package id.homebase.core.ui.screens.filesync

import id.homebase.api.client.KeyHeader
import id.homebase.api.common.SecureByteArray
import id.homebase.core.clipboard.platformFileFromPath
import id.homebase.core.filesync.FilesyncProtocol
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class FilesyncMoveTest {

    private val key = KeyHeader(ByteArray(16), SecureByteArray(ByteArray(16)))
    private val handles = mutableMapOf<Uuid, FilesyncHandle>()
    private val here = Uuid.random()
    private val target = Uuid.random()

    private fun node(name: String, folder: Boolean = false, parent: Uuid = here, version: Int = 1, removed: Boolean = false, id: Uuid = Uuid.random()): FilesyncNode {
        val node = FilesyncNode(id, parent, isFolder = folder, name = name, modifiedMs = null, sizeBytes = null, removed = removed)
        handles[node.nodeId] = FilesyncHandle(Uuid.random(), Uuid.random(), FilesyncProtocol.FileFileType, key, JsonObject(emptyMap()), null, version = version)
        return node
    }

    private fun plan(vararg nodes: FilesyncNode, path: List<Uuid> = listOf(FilesyncProtocol.RootNodeId, target), taken: Set<String> = emptySet()) =
        planMove(nodes.toList(), handles, path, taken.toMutableSet())

    @Test
    fun aNameTheFolderHasIsNumberedAndSoIsOneAnotherMoveTakes() {
        val plan = plan(node("a.txt"), node("A.TXT"), node("b.txt"), taken = setOf("a.txt"))
        assertEquals(listOf("a (1).txt", "A (2).TXT", "b.txt"), plan.moves.map { it.second })
        assertEquals(0, plan.skipped)
    }

    @Test
    fun aSpecialFolderBelowTheTopMovesOnlyBackToTheTop() {
        val desktops = node("Desktops", folder = true, id = FilesyncProtocol.DesktopsNodeId)
        assertEquals(1, plan(desktops).skipped)
        assertEquals(listOf("Desktops"), plan(desktops, path = listOf(FilesyncProtocol.RootNodeId)).moves.map { it.second })
    }

    @Test
    fun aComputersDesktopNeverMoves() {
        val laptop = node("Laptop", folder = true, parent = FilesyncProtocol.DesktopsNodeId)
        assertEquals(1, plan(laptop).skipped)
        assertEquals(1, plan(laptop, path = listOf(FilesyncProtocol.RootNodeId)).skipped)
    }

    @Test
    fun onlyFilesGoIntoDesktopsWhereTheComputersMakeTheFolders() {
        val intoDesktops = listOf(FilesyncProtocol.RootNodeId, FilesyncProtocol.DesktopsNodeId)
        val plan = plan(node("Photos 2019", folder = true), node("note.txt"), path = intoDesktops)
        assertEquals(listOf("note.txt"), plan.moves.map { it.second })
        assertEquals(1, plan.skipped)
    }

    @Test
    fun thePickerTakesFilesIntoDesktopsButNotAFolderAlone() {
        fun picker(vararg nodes: FilesyncNode) = FilesyncMovePicker(
            nodes.toList(),
            listOf(FilesyncCrumb(FilesyncProtocol.RootNodeId, null), FilesyncCrumb(FilesyncProtocol.DesktopsNodeId, "Desktops")),
            loading = false,
        )
        assertEquals(false, picker(node("Photos 2019", folder = true)).canMoveHere)
        assertEquals(true, picker(node("note.txt")).canMoveHere)
        assertEquals(true, picker(node("Photos 2019", folder = true), node("note.txt")).canMoveHere, "the plan skips the folder")
    }

    @Test
    fun aFolderNeverGoesIntoItselfOrBelowItself() {
        val outer = node("Outer", folder = true)
        val plan = plan(outer, path = listOf(FilesyncProtocol.RootNodeId, outer.nodeId, target))
        assertEquals(emptyList(), plan.moves)
        assertEquals(1, plan.skipped)
    }

    @Test
    fun whatIsThereAlreadyOrDeletedIsLeftAndANewerVersionIsSkipped() {
        val plan = plan(node("there.txt", parent = target), node("gone.txt", removed = true), node("newer.txt", version = 2))
        assertEquals(emptyList(), plan.moves)
        assertEquals(1, plan.skipped)
    }

    @Test
    fun theStateFolderNameIsNumberedInAnyFolder() {
        val plan = planMove(listOf(node(".hbsync", folder = true)), handles, listOf(FilesyncProtocol.RootNodeId, target), FilesyncNames.takenKeys(emptyList()))
        assertEquals(listOf(".hbsync (1)"), plan.moves.map { it.second })
    }

    @Test
    fun aMoveRewritesOnlyTheNameAndDropsTheLegacyRemovalKey() {
        val content = JsonObject(mapOf("v" to JsonPrimitive(1), "name" to JsonPrimitive("a.txt"), "later" to JsonPrimitive(7), "rm" to JsonPrimitive(1)))
        assertEquals(JsonObject(mapOf("v" to JsonPrimitive(1), "name" to JsonPrimitive("a (1).txt"), "later" to JsonPrimitive(7))), renamedContent(content, "a (1).txt"))
    }

    @Test
    fun roleFoldersAndRecoveredFilesStayAtTheTop() {
        val documents = FilesyncNode(Uuid.parse("0274575b-c2cf-4ac7-b39b-d56b2c121b75"), FilesyncProtocol.RootNodeId, isFolder = true, name = "Documents", modifiedMs = null, sizeBytes = null)
        val recovered = FilesyncNode(FilesyncProtocol.RecoveredFilesNodeId, FilesyncProtocol.RootNodeId, isFolder = true, name = "Recovered files", modifiedMs = null, sizeBytes = null)
        for (folder in listOf(documents, recovered)) {
            handles[folder.nodeId] = FilesyncHandle(Uuid.random(), Uuid.random(), FilesyncProtocol.FolderFileType, key, JsonObject(emptyMap()), null)
        }
        val plan = plan(documents, recovered)
        assertEquals(emptyList(), plan.moves)
        assertEquals(2, plan.skipped)
        assertFalse(recovered.takesMoves(writable = true))
        assertTrue(documents.takesMoves(writable = true))
        assertFalse(documents.takesMoves(writable = false))
    }

    @Test
    fun thePickerMovesOnlyWhereSomethingWouldMoveAndNeverIntoAMovingFolder() {
        val folder = node("Docs", folder = true)
        val root = FilesyncCrumb(here, null)
        val picker = FilesyncMovePicker(listOf(folder, node("a.txt")), listOf(root), loading = false)
        assertFalse(picker.canMoveHere, "both are here already")
        assertTrue(picker.copy(path = listOf(root, FilesyncCrumb(target, "Other"))).canMoveHere)
        assertFalse(picker.copy(path = listOf(root, FilesyncCrumb(folder.nodeId, "Docs"))).canMoveHere, "into a folder being moved")
        assertFalse(picker.copy(path = listOf(root, FilesyncCrumb(target, "Other")), loading = true).canMoveHere)
        assertTrue(picker.isMoving(folder.nodeId))
    }

    @Test
    fun aSharePickerUploadsAnywhereButAStateFolderOrWhileListing() {
        val root = FilesyncCrumb(here, null)
        val picker = FilesyncMovePicker(emptyList(), listOf(root), incoming = listOf(platformFileFromPath("/tmp/a.txt")), loading = false)
        assertTrue(picker.canMoveHere, "the root takes an upload")
        assertTrue(picker.copy(path = listOf(root, FilesyncCrumb(target, "Other"))).canMoveHere)
        assertFalse(picker.copy(path = listOf(root, FilesyncCrumb(target, ".hbsync"))).canMoveHere)
        assertFalse(picker.copy(loading = true).canMoveHere)
        assertFalse(picker.copy(loadFailed = true).canMoveHere)
    }

    @Test
    fun nothingMovesIntoAStateFolderOrBelowOne() {
        val root = FilesyncCrumb(here, null)
        val picker = FilesyncMovePicker(listOf(node("a.txt")), listOf(root), loading = false)
        assertFalse(picker.copy(path = listOf(root, FilesyncCrumb(target, ".HbSync"))).canMoveHere)
        assertFalse(picker.copy(path = listOf(root, FilesyncCrumb(target, ".hbsync"), FilesyncCrumb(Uuid.random(), "inner"))).canMoveHere)
        assertTrue(picker.copy(path = listOf(root, FilesyncCrumb(target, ".hbsync (1)"))).canMoveHere)
        assertFalse(root.notOnComputers)
    }
}
