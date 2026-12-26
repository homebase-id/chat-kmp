package id.homebase.core.ui.screens.location.history

import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.core.location.LocationPreferences
import id.homebase.core.location.emergency.EmergencyLocateResult
import id.homebase.core.location.emergency.EmergencyLocateStore
import id.homebase.core.sync.WaitingDrives
import id.homebase.core.ui.screens.location.devices.locationDb
import id.homebase.core.ui.screens.location.devices.locationDevices
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class LocationHistoryPeerEmptyStateTest {

    private val sam = OdinId("sam.dotyou.cloud")

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel(peerDomain: String?): LocationHistoryViewModel {
        val db = locationDb()
        val store = EmergencyLocateStore(EventBus(), backgroundScope)
        store.put(
            EmergencyLocateResult(peer = sam, displayName = "Sam", windowMs = 1, fetchedAtMs = 1, hours = emptyList())
        )
        return LocationHistoryViewModel(locationDevices(db), LocationPreferences(db), store, WaitingDrives(backgroundScope, db).activation, peerDomain)
    }

    @Test
    fun ownTrackingOffNeverAsksToTurnTrackingOnInSomeoneElsesHistory() = runTest {
        val vm = viewModel(peerDomain = sam.domainName)
        assertTrue(vm.uiState.value.traces.isEmpty())
        assertTrue(vm.uiState.value.allowLocationHistory)
    }

    @Test
    fun ownTrackingOffStillAsksInYourOwnHistory() = runTest {
        val vm = viewModel(peerDomain = null)
        assertFalse(vm.uiState.value.allowLocationHistory)
    }
}
