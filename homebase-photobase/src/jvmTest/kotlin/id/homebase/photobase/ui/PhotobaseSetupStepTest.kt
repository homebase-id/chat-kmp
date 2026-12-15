package id.homebase.photobase.ui

import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.miniapp.MiniAppGateState
import id.homebase.photobase.backup.BackupSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class PhotobaseSetupStepTest {
    private val granted = MiniAppGateState(installed = true, granted = true)
    private val missing = MiniAppGateState(installed = true)

    @Test
    fun aNewInstallConfirmsQualityBeforePhotosOpens() {
        assertEquals(PhotobaseSetupStep.ConfirmQuality, PhotobaseSetupUiState(granted, qualityUnconfirmed = true).step)
    }

    @Test
    fun anInstallWithNothingToConfirmOpensPhotos() {
        assertEquals(PhotobaseSetupStep.Installed, PhotobaseSetupUiState(granted).step)
    }

    @Test
    fun notInstalledShowsTheSetUpEvenWithQualityPending() {
        assertEquals(PhotobaseSetupStep.SetUp, PhotobaseSetupUiState(MiniAppGateState(installed = false), qualityUnconfirmed = true).step)
    }

    @Test
    fun aGrantStillMissingOpensPhotosWithoutAskingTheQualities() {
        assertEquals(PhotobaseSetupStep.Installed, PhotobaseSetupUiState(missing, qualityUnconfirmed = true).step)
    }

    @Test
    fun backFromTheOwnerConsoleShowsFinishingNotPhotos() {
        assertEquals(PhotobaseSetupStep.Finishing, PhotobaseSetupUiState(missing, finishing = true).step)
    }

    @Test
    fun theRecheckFindingTheGrantLeavesFinishing() {
        assertEquals(
            PhotobaseSetupStep.ConfirmQuality,
            PhotobaseSetupUiState(granted, finishing = true, qualityUnconfirmed = true).step,
        )
    }

    @Test
    fun settingsSavedBeforeTheFlagExistedNeverAsk() {
        val saved = """{"enabled":true,"photoQuality":"hd","videoQuality":"standard"}"""
        assertFalse(OdinSystemSerializer.deserialize<BackupSettings>(saved).qualityUnconfirmed)
    }
}
