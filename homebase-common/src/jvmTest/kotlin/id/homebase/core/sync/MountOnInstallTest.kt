package id.homebase.core.sync

import id.homebase.core.auth.LoginMount
import id.homebase.core.auth.awaitMounted
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MountOnInstallTest {
    private var mounted = false
    private var registered = false
    private val loginMount = MutableStateFlow(LoginMount.Mounting)
    private val calls = mutableListOf<String>()

    private suspend fun install() = mountOnInstall(
        mounted = { mounted },
        registered = { registered },
        loginMounted = { loginMount.awaitMounted() },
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
        loginMount.value = LoginMount.Mounted
        run.join()

        assertEquals(emptyList(), calls)
    }

    @Test
    fun aPreMountAfterAnErrorMountsItOnce() = runTest {
        registered = true
        val run = launch { install() }
        runCurrent()

        loginMount.value = LoginMount.Mounted
        run.join()

        assertEquals(listOf("mount again"), calls)
    }

    @Test
    fun aDriveTakenOutOfTheRegistryWhileWaitingIsNotMounted() = runTest {
        registered = true
        val run = launch { install() }
        runCurrent()

        registered = false
        loginMount.value = LoginMount.Mounted
        run.join()

        assertEquals(emptyList(), calls)
    }

    @Test
    fun aRegisteredDriveThePreMountLeftIsMountedWithoutRegisteringIt() = runTest {
        registered = true
        loginMount.value = LoginMount.Mounted

        install()

        assertEquals(listOf("mount again"), calls)
    }

    @Test
    fun aFailedLoginMountFailsTheHookAndTryAgainAfterTheNextSignInMounts() = runTest {
        registered = true
        val run = async { runCatching { install() } }
        runCurrent()

        loginMount.value = LoginMount.Failed

        assertTrue(run.await().isFailure)
        assertEquals(emptyList(), calls)

        loginMount.value = LoginMount.Mounting
        loginMount.value = LoginMount.Mounted
        install()

        assertEquals(listOf("mount again"), calls)
    }

    @Test
    fun noOneSignedInFailsTheHook() = runTest {
        registered = true
        loginMount.value = LoginMount.Idle

        assertFailsWith<IllegalStateException> { install() }
        assertEquals(emptyList(), calls)
    }

    @Test
    fun anIdentitySwapWaitsForTheNewSessionsPreMount() = runTest {
        registered = true
        loginMount.value = LoginMount.Mounted
        loginMount.value = LoginMount.Mounting
        val run = launch { install() }
        runCurrent()
        assertEquals(emptyList(), calls, "the old session's mount doesn't count")

        loginMount.value = LoginMount.Mounted
        run.join()

        assertEquals(listOf("mount again"), calls)
    }
}
