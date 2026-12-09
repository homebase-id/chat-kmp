package id.homebase.photobase.ui

import androidx.compose.material3.Text
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.photobase.backup.BackupStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class BackupStatusSummaryTest {
    @Test
    fun theSettingsRowSaysWhenWaitingPhotosAreTriedAgain() = runComposeUiTest {
        // 2100-07-01T12:00Z: the same year in every time zone.
        setContent { Text(backupStatusSummary(BackupStatus(pendingCount = 2, retryAtMs = 4_118_126_400_000), backupEnabled = true)) }

        val lines = onNodeWithText("Waiting to try again", substring = true)
            .fetchSemanticsNode().config[SemanticsProperties.Text].single().text.lines()

        assertEquals(2, lines.size, lines.toString())
        assertEquals("Waiting to try again", lines[0])
        assertTrue(lines[1].startsWith("Backup tries again after ") && "2100" in lines[1], lines[1])
    }
}
