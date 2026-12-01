package id.homebase.photobase.backup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupIndicatorTest {
    private val done = BackupStatus(backedUpCount = 5, lastSuccessMs = 1)

    private fun galleryIndicator(status: BackupStatus, backupEnabled: Boolean = true) =
        backupPhaseOf(status, backupEnabled).galleryIndicator

    @Test
    fun aFailedPhotoWaitsUntilTheRunEnds() {
        assertEquals(BackupIndicator.Working, galleryIndicator(BackupStatus(isRunning = true, failedCount = 1)))
    }

    @Test
    fun backupOffOrSignedOutShowsNothingInTheGallery() {
        assertNull(galleryIndicator(done, backupEnabled = false))
        assertNull(galleryIndicator(BackupStatus(pauseReason = BackupPauseReason.BackupOff)))
        assertNull(galleryIndicator(BackupStatus(pauseReason = BackupPauseReason.SignedOut)))
    }

    @Test
    fun justTurnedOnShowsWaiting() {
        assertEquals(BackupIndicator.Waiting, galleryIndicator(BackupStatus()))
    }

    @Test
    fun aBackupCanBeAskedForUnlessTheUsersOwnRunIsGoing() {
        assertTrue(BackupStatus().canStartBackup)
        assertTrue(BackupStatus(isRunning = true).canStartBackup)
        assertFalse(BackupStatus(isRunning = true, userRunGoing = true).canStartBackup)
    }
}
