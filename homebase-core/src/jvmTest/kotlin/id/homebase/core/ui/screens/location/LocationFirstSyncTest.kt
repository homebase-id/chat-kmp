package id.homebase.core.ui.screens.location

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.client.FailureKind
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.location.LocationPreviewProvider
import id.homebase.api.sync.FirstSync
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.core.config.LOCATION_APP
import id.homebase.core.config.locationLabeledDrive
import id.homebase.core.location.LocationPreferences
import id.homebase.core.location.emergency.EmergencyLocateStore
import id.homebase.core.sync.WaitingDrives
import id.homebase.core.ui.screens.location.devices.FindDeviceViewModel
import id.homebase.core.ui.screens.location.devices.locationDb
import id.homebase.core.ui.screens.location.devices.locationDevices
import id.homebase.core.ui.screens.location.history.LocationHistoryScreen
import id.homebase.core.ui.screens.location.history.LocationHistoryUiAction
import id.homebase.core.ui.screens.location.history.LocationHistoryViewModel
import id.homebase.core.unwired
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module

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

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun itsSubScreensFollowTheDrivesFirstSync() = runTest {
        val db = locationDb()
        val drives = WaitingDrives(backgroundScope, db, locationLabeledDrive)
        drives.start()
        val (history, find) = history(db, drives) to findDevice(db, drives)
        fun shown() = setOf(history.uiState.value.firstSync, find.uiState.value.firstSync)
        runCurrent()
        assertEquals(setOf<FirstSync>(FirstSync.Running), shown())

        drives.activation.open(LOCATION_APP)
        runCurrent()
        drives.ends(locationLabeledDrive, FailureKind.Network)
        runCurrent()
        assertEquals(setOf<FirstSync>(FirstSync.Failed(FailureKind.Network)), shown())

        drives.ends(locationLabeledDrive)
        runCurrent()
        assertEquals(setOf<FirstSync>(FirstSync.Ended), shown())
    }

    @Test
    fun tryAgainOnASubScreenMountsADriveThatWasRefused() = runTest {
        val db = locationDb()
        val drives = WaitingDrives(backgroundScope, db, locationLabeledDrive)
        drives.start()
        drives.activation.open(LOCATION_APP)
        val (history, find) = history(db, drives) to findDevice(db, drives)

        for (tryAgain in listOf<() -> Unit>({ history.onAction(LocationHistoryUiAction.SyncAgain) }, find::syncAgain)) {
            drives.manager.denyDrive(locationLabeledDrive.drive.alias)
            runCurrent()
            assertEquals<FirstSync>(FirstSync.Failed(FailureKind.PermissionDenied), find.uiState.value.firstSync)

            tryAgain()
            runCurrent()

            assertEquals<FirstSync>(FirstSync.Running, find.uiState.value.firstSync)
        }
    }

    @Test
    fun aDayIsDeletedOnlyOnceItsFilesAreHere() = runTest {
        val db = locationDb()
        val drives = WaitingDrives(backgroundScope, db, locationLabeledDrive)
        drives.start()
        drives.activation.open(LOCATION_APP)
        runCurrent()
        val history = history(db, drives)
        drives.ends(locationLabeledDrive, FailureKind.Network)
        runCurrent()

        val koin = koinApplication { modules(module { single<LocationPreviewProvider> { unwired() } }) }
        fun menu(check: SemanticsNodeInteraction.() -> Unit) = runComposeUiTest {
            setContent { KoinIsolatedContext(koin) { MaterialTheme { LocationHistoryScreen(history, onNavigateBack = {}) } } }
            onNodeWithContentDescription("More options").performClick()
            onNodeWithText("Delete history this day").check()
        }

        menu { assertIsNotEnabled() }

        drives.ends(locationLabeledDrive)
        runCurrent()
        menu { assertIsEnabled() }
    }

    private fun TestScope.history(db: DatabaseManager, drives: WaitingDrives) =
        LocationHistoryViewModel(locationDevices(db), LocationPreferences(db), EmergencyLocateStore(EventBus(), backgroundScope), drives.activation)

    private fun TestScope.findDevice(db: DatabaseManager, drives: WaitingDrives) =
        FindDeviceViewModel(null, locationDevices(db), LocationPreferences(db), drives.activation)
}
