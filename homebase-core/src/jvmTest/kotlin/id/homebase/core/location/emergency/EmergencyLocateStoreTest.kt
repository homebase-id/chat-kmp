package id.homebase.core.location.emergency

import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class EmergencyLocateStoreTest {

    private val sam = OdinId("sam.dotyou.cloud")

    private fun result(fetchedAtMs: Long) = EmergencyLocateResult(
        peer = sam, displayName = "Sam", windowMs = 1, fetchedAtMs = fetchedAtMs, hours = emptyList(),
    )

    @Test
    fun updatesForSkipsWhatTheCallerShowsThenFollowsReplacementsAndReset() = runTest(UnconfinedTestDispatcher()) {
        val store = EmergencyLocateStore(EventBus(), backgroundScope)
        val shown = result(1)
        store.put(shown)
        val seen = mutableListOf<EmergencyLocateResult?>()
        backgroundScope.launch { store.updatesFor(sam.domainName, seen = shown).collect { seen += it } }
        runCurrent()
        assertTrue(seen.isEmpty())

        val refetched = result(2)
        store.put(refetched)
        store.reset()
        runCurrent()
        assertEquals(2, seen.size)
        assertSame(refetched, seen[0])
        assertEquals(null, seen[1])
    }

    @Test
    fun updatesForKeepsAReplacementThatLandedBeforeTheCollectorStarted() = runTest(UnconfinedTestDispatcher()) {
        val store = EmergencyLocateStore(EventBus(), backgroundScope)
        val shown = result(1)
        store.put(shown)
        val refetched = result(2)
        store.put(refetched)

        val seen = mutableListOf<EmergencyLocateResult?>()
        backgroundScope.launch { store.updatesFor(sam.domainName, seen = shown).collect { seen += it } }
        runCurrent()
        assertEquals(1, seen.size)
        assertSame(refetched, seen[0])
    }

    @Test
    fun updatesForReportsAResultArrivingWhenNoneWasShown() = runTest(UnconfinedTestDispatcher()) {
        val store = EmergencyLocateStore(EventBus(), backgroundScope)
        val seen = mutableListOf<EmergencyLocateResult?>()
        backgroundScope.launch { store.updatesFor(sam.domainName, seen = null).collect { seen += it } }
        runCurrent()
        assertTrue(seen.isEmpty())

        val fetched = result(1)
        store.put(fetched)
        runCurrent()
        assertEquals(1, seen.size)
        assertSame(fetched, seen[0])
    }
}
