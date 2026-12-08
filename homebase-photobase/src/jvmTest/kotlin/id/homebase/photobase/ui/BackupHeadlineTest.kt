package id.homebase.photobase.ui

import id.homebase.photobase.backup.BackupIndicator
import id.homebase.photobase.backup.BackupPauseReason
import id.homebase.photobase.backup.BackupRetryWait
import id.homebase.photobase.backup.BackupStatus
import id.homebase.photobase.backup.BackupWork
import id.homebase.photobase.backup.BackupWorkStage
import id.homebase.photobase.backup.HeldVideos
import id.homebase.photobase.backup.backupPhaseOf
import id.homebase.resources.MR
import id.homebase.resources.photobase_status_all_backed_up
import id.homebase.resources.photobase_status_failing
import id.homebase.resources.photobase_status_paused_background_refresh
import id.homebase.resources.photobase_status_paused_library
import id.homebase.resources.photobase_status_paused_network
import id.homebase.resources.photobase_status_paused_off
import id.homebase.resources.photobase_status_paused_storage
import id.homebase.resources.photobase_status_retrying
import id.homebase.resources.photobase_status_running
import id.homebase.resources.photobase_status_up_to_date
import id.homebase.resources.photobase_status_videos_app_open
import id.homebase.resources.photobase_status_videos_wifi
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.compose.resources.StringResource

class BackupHeadlineTest {
    private class Case(
        val name: String,
        val status: BackupStatus,
        val headline: BackupHeadline,
        val icon: BackupIndicator,
        val enabled: Boolean = true,
    )

    private val done = BackupStatus(backedUpCount = 5, lastSuccessMs = 1)
    private val workLeft = done.copy(pendingCount = 2)

    private fun plain(resource: StringResource) = BackupHeadline.Plain(resource)

    private val cases = listOf(
        Case("off", done, plain(MR.string.photobase_status_paused_off), BackupIndicator.Paused, enabled = false),
        Case("a run going", workLeft.copy(isRunning = true), plain(MR.string.photobase_status_running), BackupIndicator.Working),
        Case(
            "a run going after a pause",
            workLeft.copy(isRunning = true, pauseReason = BackupPauseReason.StorageFull),
            plain(MR.string.photobase_status_running),
            BackupIndicator.Working,
        ),
        Case("paused", workLeft.copy(pauseReason = BackupPauseReason.NoNetwork), plain(MR.string.photobase_status_paused_network), BackupIndicator.Paused),
        Case(
            "paused with a send finishing",
            workLeft.copy(pauseReason = BackupPauseReason.NoNetwork, uploadingCount = 1),
            plain(MR.string.photobase_status_paused_network),
            BackupIndicator.Paused,
        ),
        Case(
            "uploads going after a pause that holds back only runs",
            workLeft.copy(pauseReason = BackupPauseReason.WaitingForCharging, uploadingCount = 1),
            plain(MR.string.photobase_status_running),
            BackupIndicator.Working,
        ),
        Case(
            "the Outbox sending after a pause that holds back only runs",
            workLeft.copy(
                pauseReason = BackupPauseReason.LowBattery,
                working = listOf(BackupWork(isVideo = true, stage = BackupWorkStage.Uploading)),
            ),
            plain(MR.string.photobase_status_running),
            BackupIndicator.Working,
        ),
        Case(
            "turned back on, a run going",
            workLeft.copy(isRunning = true, pauseReason = BackupPauseReason.BackupOff),
            plain(MR.string.photobase_status_running),
            BackupIndicator.Working,
        ),
        Case(
            "turned back on, no run yet",
            workLeft.copy(pauseReason = BackupPauseReason.BackupOff),
            plain(MR.string.photobase_status_up_to_date),
            BackupIndicator.Waiting,
        ),
        Case(
            "uploads going after the phone got too hot",
            workLeft.copy(pauseReason = BackupPauseReason.TooHot, uploadingCount = 1),
            plain(MR.string.photobase_status_running),
            BackupIndicator.Working,
        ),
        Case("uploads going", workLeft.copy(uploadingCount = 1), plain(MR.string.photobase_status_running), BackupIndicator.Working),
        Case(
            "no access to the photos",
            workLeft.copy(pauseReason = BackupPauseReason.NoLibraryAccess),
            plain(MR.string.photobase_status_paused_library),
            BackupIndicator.NeedsAttention,
        ),
        Case(
            "paused until the user acts",
            workLeft.copy(pauseReason = BackupPauseReason.StorageFull),
            plain(MR.string.photobase_status_paused_storage),
            BackupIndicator.NeedsAttention,
        ),
        Case(
            "the Outbox still sending",
            workLeft.copy(working = listOf(BackupWork(isVideo = false, stage = BackupWorkStage.Uploading))),
            plain(MR.string.photobase_status_running),
            BackupIndicator.Working,
        ),
        Case(
            "failing",
            done.copy(failedCount = 3),
            BackupHeadline.Counted(MR.plurals.photobase_status_failing, 3),
            BackupIndicator.NeedsAttention,
        ),
        Case("all backed up", done, plain(MR.string.photobase_status_all_backed_up), BackupIndicator.UpToDate),
        Case(
            "all backed up, Background App Refresh off",
            done.copy(backgroundRefreshOff = true),
            plain(MR.string.photobase_status_all_backed_up),
            BackupIndicator.UpToDate,
        ),
        Case(
            "a foreground run, Background App Refresh off",
            workLeft.copy(isRunning = true, backgroundRefreshOff = true),
            plain(MR.string.photobase_status_running),
            BackupIndicator.Working,
        ),
        Case(
            "work left, Background App Refresh off",
            workLeft.copy(backgroundRefreshOff = true),
            plain(MR.string.photobase_status_paused_background_refresh),
            BackupIndicator.Paused,
        ),
        Case("work left", workLeft, plain(MR.string.photobase_status_up_to_date), BackupIndicator.Waiting),
        Case(
            "everything left waits to be tried again",
            workLeft.copy(retryWait = BackupRetryWait(5, "nope")),
            plain(MR.string.photobase_status_retrying),
            BackupIndicator.Waiting,
        ),
        Case(
            "everything left waits to be tried again, Background App Refresh off",
            workLeft.copy(retryWait = BackupRetryWait(5, null), backgroundRefreshOff = true),
            plain(MR.string.photobase_status_retrying),
            BackupIndicator.Waiting,
        ),
        Case(
            "a pause comes before a wait to try again",
            workLeft.copy(retryWait = BackupRetryWait(5, "nope"), pauseReason = BackupPauseReason.NoNetwork),
            plain(MR.string.photobase_status_paused_network),
            BackupIndicator.Paused,
        ),
        Case("just turned on", BackupStatus(), plain(MR.string.photobase_status_up_to_date), BackupIndicator.Waiting),
        Case(
            "only videos left, on cellular",
            workLeft.copy(heldVideos = HeldVideos.Wifi),
            plain(MR.string.photobase_status_videos_wifi),
            BackupIndicator.Paused,
        ),
        Case(
            "only large videos left, Background App Refresh off",
            workLeft.copy(heldVideos = HeldVideos.AppOpen, backgroundRefreshOff = true),
            plain(MR.string.photobase_status_videos_app_open),
            BackupIndicator.Paused,
        ),
    )

    @Test
    fun theHeadlineAndTheIconComeFromOneState() {
        for (case in cases) {
            val phase = backupPhaseOf(case.status, case.enabled)
            assertEquals(case.headline to case.icon, backupHeadlineOf(phase) to phase.indicator, case.name)
        }
    }
}
