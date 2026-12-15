package id.homebase.core.ui.screens.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import id.homebase.photobase.backup.BackupFailure
import id.homebase.photobase.backup.BackupPauseReason
import id.homebase.photobase.backup.BackupStatus
import id.homebase.photobase.backup.BackupWork
import id.homebase.photobase.backup.BackupWorkStage
import id.homebase.photobase.ui.BackupStatusContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class BackupStatusContentTest {
    private var retries = 0

    private fun ComposeUiTest.content(status: BackupStatus, backupEnabled: Boolean = true, modifier: Modifier = Modifier) = setContent {
        MaterialTheme { Box(modifier) { BackupStatusContent(status, backupEnabled, onRetry = { retries++ }) } }
    }

    @Test
    fun turnedOffSaysSoEvenWithNothingLeftToDo() = runComposeUiTest {
        content(BackupStatus(backedUpCount = 3), backupEnabled = false)
        waitUntilExactlyOneExists(hasText("Backup is off"))
    }

    @Test
    fun turnedOnWithNothingLeftSaysAllBackedUp() = runComposeUiTest {
        content(BackupStatus(backedUpCount = 3))
        waitUntilExactlyOneExists(hasText("All photos backed up"))
    }

    @Test
    fun allDoneHasNoProgressBarOrFailures() = runComposeUiTest {
        content(BackupStatus(backedUpCount = 3))
        onNodeWithTag("backupStatusHero").assertExists()
        onNodeWithTag("backupStatusProgress").assertDoesNotExist()
        onNodeWithTag("backupStatusFailures").assertDoesNotExist()
    }

    @Test
    fun workLeftShowsTheProgressBar() = runComposeUiTest {
        content(BackupStatus(backedUpCount = 3, pendingCount = 2))
        onNodeWithTag("backupStatusProgress", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aVideoBeingPreparedShowsWhatAndHowFar() = runComposeUiTest {
        content(BackupStatus(isRunning = true, pendingCount = 1, working = listOf(BackupWork(true, BackupWorkStage.Preparing, 37))))
        waitUntilExactlyOneExists(hasText("Preparing a video"))
        waitUntilExactlyOneExists(hasText("37%"))
    }

    @Test
    fun nothingStartedHasNoWorkSection() = runComposeUiTest {
        content(BackupStatus(pendingCount = 2))
        onNodeWithTag("backupStatusWork").assertDoesNotExist()
    }

    @Test
    fun photosWaitingToBeTriedAgainSayAfterWhen() = runComposeUiTest {
        content(BackupStatus(pendingCount = 41, retryAtMs = MID_2100))
        waitUntilExactlyOneExists(hasText("Waiting to try again"))
        val after = onNodeWithText("Backup tries again after", substring = true).fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        assertTrue("2100" in after, after)
    }

    @Test
    fun waitingForTheNextBackupSaysNothingAboutTryingAgain() = runComposeUiTest {
        content(BackupStatus(pendingCount = 2))
        waitUntilExactlyOneExists(hasText("Waiting for the next backup"))
        onNodeWithText("Backup tries again after", substring = true).assertDoesNotExist()
    }

    @Test
    fun theThreeCountsHaveOneLineLabelsOnAPhone() = runComposeUiTest {
        content(BackupStatus(pendingCount = 2), modifier = Modifier.requiredWidth(360.dp))
        val heights = listOf("Backed up", "Waiting", "In progress").map { onNodeWithText(it).getBoundsInRoot().height }
        assertEquals(1, heights.distinct().size, "label heights $heights")
    }

    @Test
    fun nothingCountedYetSaysSoInsteadOfZeros() = runComposeUiTest {
        content(BackupStatus(pauseReason = BackupPauseReason.WaitingForWifi, countsRead = true))
        waitUntilExactlyOneExists(hasText("No photos counted yet."))
        onNodeWithText("Backed up").assertDoesNotExist()
        onNodeWithText("Left to back up").assertDoesNotExist()
    }

    @Test
    fun beforeTheCountsAreReadThereIsNoNoteAndWhileTheFirstRunListsNoZeros() = runComposeUiTest {
        var status by mutableStateOf(BackupStatus())
        setContent { MaterialTheme { BackupStatusContent(status, backupEnabled = true, onRetry = {}) } }
        onNodeWithText("No photos counted yet.").assertDoesNotExist()
        status = BackupStatus(countsRead = true, isRunning = true)
        waitUntilExactlyOneExists(hasText("No photos counted yet."))
        onNodeWithText("Backed up").assertDoesNotExist()
        onNodeWithText("Left to back up").assertDoesNotExist()
    }

    @Test
    fun photosAlreadyBackedUpShowTheCounts() = runComposeUiTest {
        content(BackupStatus(backedUpCount = 3))
        waitUntilExactlyOneExists(hasText("Backed up"))
        onNodeWithText("No photos counted yet.").assertDoesNotExist()
    }

    @Test
    fun failuresOfferARetry() = runComposeUiTest {
        content(BackupStatus(failedCount = 1, failures = listOf(BackupFailure("asset", "reason"))))
        onNodeWithTag("backupStatusRetry").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, retries)
    }

    @Test
    fun theOtherPanelsStayPutAsWorkComesAndGoes() = runComposeUiTest {
        val noWork = BackupStatus(
            isRunning = true, pendingCount = 2, backedUpBytes = 1_000, failedCount = 1, failures = listOf(BackupFailure("asset", "reason")),
        )
        var status by mutableStateOf(noWork)
        setContent { MaterialTheme { BackupStatusContent(status, backupEnabled = true, onRetry = {}) } }
        val panels = listOf("backupStatusDetails", "backupStatusFailures")
        fun tops() = panels.map { onNodeWithTag(it).getBoundsInRoot().top }
        val before = tops()
        status = noWork.copy(working = listOf(BackupWork(false, BackupWorkStage.Uploading, 50)))
        onNodeWithTag("backupStatusWork").assertExists()
        assertEquals(before, tops())
        status = noWork
        onNodeWithTag("backupStatusWork").assertDoesNotExist()
        assertEquals(before, tops())
    }

    private companion object {
        // 2100-07-01T12:00Z: the same year in every time zone.
        const val MID_2100 = 4_118_126_400_000
    }
}
