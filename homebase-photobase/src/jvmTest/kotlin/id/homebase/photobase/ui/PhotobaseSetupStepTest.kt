package id.homebase.photobase.ui

import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.photobase.backup.BackupSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class PhotobaseSetupStepTest {
    @Test
    fun anInstallOpensPhotos() {
        assertEquals(PhotobaseSetupStep.Installed, PhotobaseSetupUiState(installed = true).step)
    }

    @Test
    fun notInstalledShowsOnboarding() {
        assertEquals(PhotobaseSetupStep.Onboarding, PhotobaseSetupUiState(installed = false).step)
    }

    @Test
    fun backFromTheOwnerConsoleShowsFinishingNotOnboarding() {
        assertEquals(PhotobaseSetupStep.Finishing, PhotobaseSetupUiState(installed = false, finishing = true).step)
    }

    @Test
    fun theRecheckFindingTheInstallLeavesFinishing() {
        assertEquals(PhotobaseSetupStep.Installed, PhotobaseSetupUiState(installed = true, finishing = true).step)
    }

    @Test
    fun settingsSavedBeforeTheFlagExistedDoNotTurnBackupOn() {
        val saved = """{"enabled":false,"photoQuality":"hd","videoQuality":"standard","qualityUnconfirmed":true}"""
        assertFalse(OdinSystemSerializer.deserialize<BackupSettings>(saved).turnOnAtInstall)
    }
}
