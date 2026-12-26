package id.homebase.core.ui.screens.location

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.client.FailureKind
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.sync.FirstSync
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.OutboxUploader
import id.homebase.api.youauth.AppDrives
import id.homebase.core.config.locationLabeledDrive
import id.homebase.core.feed.newInMemoryJdbcDriver
import id.homebase.core.location.LocationPreferences
import id.homebase.core.location.emergency.EmergencyLocateStore
import id.homebase.core.location.tracking.LocationDeviceId
import id.homebase.core.sync.WaitingDrives
import id.homebase.core.ui.screens.location.devices.FindDeviceViewModel
import id.homebase.core.ui.screens.location.devices.LocationDeviceDirectory
import id.homebase.core.ui.screens.location.history.LocationHistoryViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class LocationFirstSyncTest {
    @Test
    fun theHomeLoadsFailsOrHasNoHistoryAsItsFirstSyncSays() = runComposeUiTest {
        var firstSync by mutableStateOf<FirstSync>(FirstSync.Running)
        var retries = 0
        setContent {
            MaterialTheme {
                LocationTileHomeContent(
                    uiState = LocationUiState(firstSync = firstSync), innerPadding = PaddingValues(),
                    onOpenEmergency = {}, onOpenHistory = {}, onOpenLiveSharing = {}, onOpenSettings = {}, onSyncAgain = { retries++ },
                )
            }
        }
        val none = "No locations recorded yet today"
        val off = "Turn on tracking on your phone"
        onNodeWithText("Loading...").assertExists()
        for (text in listOf(none, off)) onAllNodesWithText(text).assertCountEquals(0)

        firstSync = FirstSync.Failed(FailureKind.Other)
        onAllNodesWithText("Couldn't load Location.").onFirst().assertExists()
        onNodeWithText("Try again").performClick()
        runOnIdle { assertEquals(1, retries) }
        for (text in listOf(none, off)) onAllNodesWithText(text).assertCountEquals(0)

        firstSync = FirstSync.Ended
        for (text in listOf(none, off)) onNodeWithText(text).assertExists()
    }

    @Test
    fun itsSubScreensFollowTheDrivesFirstSync() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val db = DatabaseManager({ newInMemoryJdbcDriver() }, dispatcher = dispatcher, readDispatcher = dispatcher)
        val drives = WaitingDrives(backgroundScope, db, locationLabeledDrive)
        drives.start()
        val uploader = object : OutboxUploader {
            override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {}
        }
        val directory = LocationDeviceDirectory(db, CredentialsManager(), LocationDeviceId(), AppDrives(), OutboxSync(db, uploader, EventBus(), backgroundScope))
        val history = LocationHistoryViewModel(directory, LocationPreferences(db), EmergencyLocateStore(EventBus(), backgroundScope), drives.activation)
        val find = FindDeviceViewModel(null, directory, LocationPreferences(db), drives.activation)
        fun shown() = setOf(history.uiState.value.firstSync, find.uiState.value.firstSync)
        runCurrent()
        assertEquals(setOf<FirstSync>(FirstSync.Running), shown())

        drives.activation.open(locationLabeledDrive)
        runCurrent()
        drives.ends(locationLabeledDrive, FailureKind.Network)
        runCurrent()
        assertEquals(setOf<FirstSync>(FirstSync.Failed(FailureKind.Network)), shown())

        drives.ends(locationLabeledDrive)
        runCurrent()
        assertEquals(setOf<FirstSync>(FirstSync.Ended), shown())
        Dispatchers.resetMain()
    }
}
