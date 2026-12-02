package id.homebase.core.ui.screens.filesync

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.uuid.Uuid

// A read of who a file is shared with that the server refused used to spin for good.
@OptIn(ExperimentalTestApi::class)
class FilesyncSharedWithFailureTest {
    private val node = FilesyncNode(Uuid.random(), Uuid.random(), isFolder = false, name = "Team.txt", modifiedMs = null, sizeBytes = 1)
    private val spinners = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)

    @Test
    fun aFailedReadSaysSoInsteadOfSpinning() = runComposeUiTest {
        setContent {
            FilesyncSharedWithSection(node, FilesyncSharingState(on = true, sharedWith = FilesyncSharedWith(node.nodeId, failed = true)), onAction = {})
        }
        onNodeWithTag(FILESYNC_SHARED_WITH_FAILED_TAG).assertIsDisplayed()
        onAllNodes(spinners).assertCountEquals(0)
    }

    @Test
    fun aReadStillUnderwaySpins() = runComposeUiTest {
        setContent {
            FilesyncSharedWithSection(node, FilesyncSharingState(on = true, sharedWith = FilesyncSharedWith(node.nodeId)), onAction = {})
        }
        onAllNodes(spinners).assertCountEquals(1)
    }
}
