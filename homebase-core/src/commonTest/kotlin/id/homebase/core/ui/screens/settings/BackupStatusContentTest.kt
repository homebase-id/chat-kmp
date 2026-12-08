package id.homebase.core.ui.screens.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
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
import id.homebase.photobase.backup.BackupRetryWait
import id.homebase.photobase.backup.BackupStatus
import id.homebase.photobase.backup.BackupWork
import id.homebase.photobase.backup.BackupWorkStage
import id.homebase.photobase.ui.BackupStatusContent
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class BackupStatusContentTest {
    private var retries = 0

    private fun ComposeUiTest.content(status: BackupStatus, backupEnabled: Boolean = true) = setContent {
        MaterialTheme { BackupStatusContent(status, backupEnabled, onRetry = { retries++ }) }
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
    fun photosWaitingToBeTriedAgainSayAfterWhenAndWhatTheLastTryEndedIn() = runComposeUiTest {
        content(BackupStatus(pendingCount = 41, retryWait = BackupRetryWait(atMs = 4_102_444_800_000, reason = "Invalid drive id")))
        waitUntilExactlyOneExists(hasText("Waiting to try again"))
        waitUntilExactlyOneExists(hasText("Backup tries again after", substring = true))
        waitUntilExactlyOneExists(hasText("Last try: Invalid drive id"))
    }

    @Test
    fun aWaitWithNoReasonSaysOnlyWhen() = runComposeUiTest {
        content(BackupStatus(pendingCount = 2, retryWait = BackupRetryWait(atMs = 4_102_444_800_000, reason = null)))
        waitUntilExactlyOneExists(hasText("Backup tries again after", substring = true))
        onNodeWithText("Last try", substring = true).assertDoesNotExist()
    }

    @Test
    fun waitingForTheNextBackupSaysNothingAboutTryingAgain() = runComposeUiTest {
        content(BackupStatus(pendingCount = 2))
        waitUntilExactlyOneExists(hasText("Waiting for the next backup"))
        onNodeWithText("Backup tries again after", substring = true).assertDoesNotExist()
    }

    @Test
    fun theThreeCountsHaveOneLineLabelsOnAPhone() = runComposeUiTest {
        setContent {
            MaterialTheme { Box(Modifier.width(360.dp)) { BackupStatusContent(BackupStatus(pendingCount = 2), backupEnabled = true, onRetry = {}) } }
        }
        val heights = listOf("Backed up", "Waiting", "In progress").map { onNodeWithText(it).getBoundsInRoot().height }
        assertEquals(1, heights.distinct().size, "label heights $heights")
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
}
