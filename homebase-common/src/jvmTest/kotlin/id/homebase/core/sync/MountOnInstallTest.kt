package id.homebase.core.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class MountOnInstallTest {
    private var mounted = false
    private var registered = false
    private val startupMounted = CompletableDeferred<Unit>()
    private val calls = mutableListOf<String>()

    private suspend fun install() = mountOnInstall(
        mounted = { mounted },
        registered = { registered },
        startupMounted = { startupMounted.await() },
        activate = { calls += "activate" },
        mountAgain = { calls += "mount again" },
    )

    @Test
    fun anUnregisteredDriveIsActivated() = runTest {
        install()

        assertEquals(listOf("activate"), calls)
    }

    @Test
    fun aRegisteredMountedDriveIsLeftAlone() = runTest {
        registered = true
        mounted = true

        install()

        assertEquals(emptyList(), calls)
    }

    @Test
    fun aRegisteredDriveWaitsForTheLoginPreMount() = runTest {
        registered = true
        val run = launch { install() }
        runCurrent()
        assertEquals(emptyList(), calls, "nothing before the pre-mount has run")

        mounted = true
        startupMounted.complete(Unit)
        run.join()

        assertEquals(emptyList(), calls)
    }

    @Test
    fun aPreMountAfterAnErrorMountsItOnce() = runTest {
        registered = true
        val run = launch { install() }
        runCurrent()

        startupMounted.complete(Unit)
        run.join()

        assertEquals(listOf("mount again"), calls)
    }

    @Test
    fun aDriveTakenOutOfTheRegistryWhileWaitingIsNotMounted() = runTest {
        registered = true
        val run = launch { install() }
        runCurrent()

        registered = false
        startupMounted.complete(Unit)
        run.join()

        assertEquals(emptyList(), calls)
    }

    @Test
    fun aRegisteredDriveThePreMountLeftIsMountedWithoutRegisteringIt() = runTest {
        registered = true
        startupMounted.complete(Unit)

        install()

        assertEquals(listOf("mount again"), calls)
    }
}
