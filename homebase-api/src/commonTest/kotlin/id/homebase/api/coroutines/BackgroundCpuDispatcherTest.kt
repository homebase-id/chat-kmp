package id.homebase.api.coroutines

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class BackgroundCpuDispatcherTest {
    @Test
    fun cpuDispatcherIsDefaultWithoutCpuWork() = runTest {
        assertSame(Dispatchers.Default, cpuDispatcher())
    }

    @Test
    fun cpuDispatcherIsTheOneCpuWorkCarries() = runTest {
        withContext(CpuWork(backgroundCpuDispatcher)) {
            assertSame(backgroundCpuDispatcher, cpuDispatcher())
        }
    }

    @Test
    fun runsMoreJobsThanCoresAndReturnsEachResult() = runTest {
        val results = withContext(backgroundCpuDispatcher) {
            coroutineScope {
                (1..64).map { n -> async { (1..n).sum() } }.awaitAll()
            }
        }
        assertEquals((1..64).map { n -> n * (n + 1) / 2 }, results)
    }
}
