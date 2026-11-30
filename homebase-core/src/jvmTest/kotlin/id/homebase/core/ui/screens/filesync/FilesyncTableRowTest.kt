package id.homebase.core.ui.screens.filesync

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class FilesyncTableRowTest {

    private val node = FilesyncNode(Uuid.random(), Uuid.random(), isFolder = false, name = "report.pdf", modifiedMs = 1, sizeBytes = 5)
    private val folder = FilesyncNode(Uuid.random(), Uuid.random(), isFolder = true, name = "Photos", modifiedMs = null, sizeBytes = null)

    private fun recorded(
        node: FilesyncNode = this.node,
        selected: Boolean = false,
        selecting: Boolean = false,
        inGroup: Boolean = false,
        block: ComposeUiTest.() -> Unit,
    ): List<FilesyncUiAction> {
        val actions = mutableListOf<FilesyncUiAction>()
        runComposeUiTest {
            setContent {
                MaterialTheme {
                    TableRow(
                        node = node,
                        selected = selected,
                        progress = null,
                        columns = TableColumns(modified = true, kind = true),
                        actions = FilesyncBrowserActions(onAction = { actions += it }, onAskRestore = {}),
                        onSelect = { mode -> actions += FilesyncUiAction.Select(node.nodeId, mode) },
                        selecting = selecting,
                        inGroup = inGroup,
                    )
                }
            }
            block()
            waitForIdle()
        }
        return actions
    }

    @Test
    fun aMouseClickBesideTheNameSelectsAndDoesNotOpen() {
        val actions = recorded { onRoot().performMouseInput { click(Offset(width * 0.6f, centerY)) } }
        assertEquals(listOf<FilesyncUiAction>(FilesyncUiAction.Select(node.nodeId)), actions)
    }

    @Test
    fun aMouseClickOnTheNameOpensLikeALink() {
        // The row merges its text, so the name itself is found in the unmerged tree.
        val actions = recorded {
            onNodeWithText(node.name, useUnmergedTree = true).performMouseInput { click() }
            // It waits out a double-click first.
            mainClock.advanceTimeBy(1_000)
        }
        assertEquals(listOf<FilesyncUiAction>(FilesyncUiAction.NodeClicked(node)), actions)
    }

    @Test
    fun aDoubleClickOnTheNameOpensOnce() {
        val actions = recorded { onNodeWithText(node.name, useUnmergedTree = true).performMouseInput { doubleClick() } }
        assertEquals(listOf<FilesyncUiAction>(FilesyncUiAction.NodeClicked(node)), actions)
    }

    @Test
    fun aCtrlClickOnTheNameStillPicksTheRow() {
        val actions = recorded {
            onNodeWithText(node.name, useUnmergedTree = true).performMultiModalInput {
                key { keyDown(Key.CtrlLeft) }
                mouse { click() }
                key { keyUp(Key.CtrlLeft) }
            }
        }
        assertEquals(listOf<FilesyncUiAction>(FilesyncUiAction.Select(node.nodeId, FilesyncSelectMode.Toggle)), actions)
    }

    @Test
    fun aMouseDoubleClickOpens() {
        val actions = recorded { onNodeWithText(node.name).performMouseInput { doubleClick() } }
        assertEquals(FilesyncUiAction.NodeClicked(node), actions.last())
        assertEquals(1, actions.count { it is FilesyncUiAction.NodeClicked })
    }

    @Test
    fun aClickBesideTheRowsButtonsSelects() {
        val actions = recorded(folder) { onRoot().performMouseInput { click(Offset(width - 70.dp.toPx(), centerY)) } }
        assertEquals(listOf<FilesyncUiAction>(FilesyncUiAction.Select(folder.nodeId)), actions)
    }

    @Test
    fun aClickOnShareAsksWhereWithoutSelecting() {
        val actions = recorded {
            onRoot().performMouseInput { moveTo(center) }
            waitForIdle()
            onNodeWithContentDescription("Share…").performMouseInput { click() }
        }
        assertEquals(listOf<FilesyncUiAction>(FilesyncUiAction.AskShare(listOf(node))), actions)
    }

    @Test
    fun aTapOpensWithoutSelecting() {
        val actions = recorded { onNodeWithText(node.name).performTouchInput { click() } }
        assertEquals(listOf<FilesyncUiAction>(FilesyncUiAction.NodeClicked(node)), actions)
    }

    @Test
    fun aClickOpensALiveNodeAndAsksToRestoreADeletedFile() {
        val actions = mutableListOf<FilesyncUiAction>()
        val restoring = mutableListOf<FilesyncNode>()
        val browser = FilesyncBrowserActions(onAction = { actions += it }, onAskRestore = { restoring += it })
        val deleted = node.copy(removed = true, versionMs = 1)
        listOf(node, folder, deleted).forEach(browser::click)
        assertEquals(listOf<FilesyncUiAction>(FilesyncUiAction.NodeClicked(node), FilesyncUiAction.NodeClicked(folder)), actions)
        assertEquals(listOf(deleted), restoring)
    }

    @Test
    fun aCtrlClickAddsTheRowWithoutOpeningIt() {
        val actions = recorded {
            onNodeWithText(node.name).performMultiModalInput {
                key { keyDown(Key.CtrlLeft) }
                mouse { click() }
                key { keyUp(Key.CtrlLeft) }
            }
        }
        assertEquals(listOf<FilesyncUiAction>(FilesyncUiAction.Select(node.nodeId, FilesyncSelectMode.Toggle)), actions)
    }

    @Test
    fun aShiftClickSelectsARange() {
        val actions = recorded {
            onNodeWithText(node.name).performMultiModalInput {
                key { keyDown(Key.ShiftLeft) }
                mouse { click() }
                key { keyUp(Key.ShiftLeft) }
            }
        }
        assertEquals(listOf<FilesyncUiAction>(FilesyncUiAction.Select(node.nodeId, FilesyncSelectMode.Range)), actions)
    }

    @Test
    fun theCheckboxOnHoverAddsTheRow() {
        val actions = recorded {
            onRoot().performMouseInput { moveTo(center) }
            waitForIdle()
            onNodeWithContentDescription("Select ${node.name}").performMouseInput { click() }
        }
        assertEquals(listOf<FilesyncUiAction>(FilesyncUiAction.Select(node.nodeId, FilesyncSelectMode.Toggle)), actions)
    }

    @Test
    fun onceRowsArePickedATapPicksInsteadOfOpening() {
        val actions = recorded(selecting = true) { onNodeWithText(node.name).performTouchInput { click() } }
        assertEquals(listOf<FilesyncUiAction>(FilesyncUiAction.Select(node.nodeId, FilesyncSelectMode.Toggle)), actions)
    }

    @Test
    fun aRightClickInsideTheSelectionKeepsItAndOffersItsMenu() {
        val actions = recorded(selected = true, selecting = true, inGroup = true) {
            onNodeWithText(node.name).performMouseInput { rightClick() }
            waitForIdle()
            onNodeWithText("Clear selection").assertExists()
        }
        assertEquals(emptyList(), actions)
    }

    @Test
    fun theMenusDownloadSavesStraightAway() {
        val actions = recorded(selected = true) {
            onNodeWithText(node.name).performMouseInput { rightClick() }
            waitForIdle()
            onNodeWithText("Download").performMouseInput { click() }
        }
        assertEquals(FilesyncUiAction.SendTo(node, FilesyncShareTarget.Download), actions.last())
        assertEquals(1, actions.count { it is FilesyncUiAction.SendTo })
    }
}
