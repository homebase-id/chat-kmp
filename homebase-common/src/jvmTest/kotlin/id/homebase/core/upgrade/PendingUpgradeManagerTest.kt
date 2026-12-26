package id.homebase.core.upgrade

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.upgrade.UpgradeStatus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.storage.SharedPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private class TestClock(var fixedInstant: Instant) : Clock {
    override fun now(): Instant = fixedInstant
}

private val STUB_CHECK: suspend () -> UpgradeStatus = { UpgradeStatus.NONE }

class PendingUpgradeManagerTest {

    private val testDomain = OdinId("test.homebase.id")

    private suspend fun createCredentialsManager(): CredentialsManager {
        val cm = CredentialsManager()
        val creds = ApiCredentials.create(
            domain = testDomain,
            clientAccessToken = "test-token",
            sharedSecret = SecureByteArray("test-secret".encodeToByteArray()),
        )
        cm.storeCredentials(creds)
        cm.setActiveCredentials(creds)
        return cm
    }

    @BeforeTest
    fun clearPersistedState() {
        SharedPreferences.remove(PendingUpgradeManager.KEY_FIRST_SEEN_MS)
    }

    @Test
    fun initialState_isNone() = runTest {
        val cm = createCredentialsManager()
        val manager = PendingUpgradeManager(cm, STUB_CHECK)
        assertIs<PendingUpgradeState.None>(manager.state.value)
    }

    @Test
    fun upgradeRequired_emitsSnackbar_whenFirstSeen() = runTest {
        val cm = createCredentialsManager()
        val manager = PendingUpgradeManager(cm, STUB_CHECK)
        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)

        val state = assertIs<PendingUpgradeState.ShowCard>(manager.state.value)
        assertTrue(state.upgradeUrl.startsWith("https://test.homebase.id/owner/data-upgrade"))
    }

    @Test
    fun upgradeRequired_emitsDialog_after7Days() = runTest {
        val eightDaysAgo = Clock.System.now() - 8.days
        val cm = createCredentialsManager()

        val oldManager = PendingUpgradeManager(cm, STUB_CHECK, clock = TestClock(eightDaysAgo))
        oldManager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)

        val newManager = PendingUpgradeManager(cm, STUB_CHECK, clock = Clock.System)
        newManager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)

        val state = assertIs<PendingUpgradeState.ShowDialog>(newManager.state.value)
        assertTrue(state.upgradeUrl.startsWith("https://test.homebase.id/owner/data-upgrade"))
    }

    @Test
    fun aNudgeShowsTheCardAndNeverTheDialog() = runTest {
        val cm = createCredentialsManager()
        val manager = PendingUpgradeManager(cm, STUB_CHECK, clock = TestClock(Clock.System.now() + 30.days))
        manager.onUpgradeCheckResult(UpgradeStatus.NUDGE)
        assertIs<PendingUpgradeState.ShowCard>(manager.state.value)

        manager.later()
        manager.onUpgradeCheckResult(UpgradeStatus.NUDGE)
        assertIs<PendingUpgradeState.PutOff>(manager.state.value)
    }

    @Test
    fun aNudgeKeepsNoFirstSighting_soARequiredStepAfterItGetsItsOwnWeek() = runTest {
        val cm = createCredentialsManager()
        PendingUpgradeManager(cm, STUB_CHECK, clock = TestClock(Clock.System.now() - 8.days))
            .onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        val manager = PendingUpgradeManager(cm, STUB_CHECK)
        manager.onUpgradeCheckResult(UpgradeStatus.NUDGE)
        assertEquals(0L, SharedPreferences.getLong(PendingUpgradeManager.KEY_FIRST_SEEN_MS))

        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        assertIs<PendingUpgradeState.ShowCard>(manager.state.value)
    }

    @Test
    fun upgradeNotRequired_clearsState() = runTest {
        val cm = createCredentialsManager()
        val manager = PendingUpgradeManager(cm, STUB_CHECK)
        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        manager.onUpgradeCheckResult(UpgradeStatus.NONE)

        assertIs<PendingUpgradeState.None>(manager.state.value)
    }

    @Test
    fun dialogAfter7Days_staysOnRepeatedChecks() = runTest {
        val eightDaysAgo = Clock.System.now() - 8.days
        val cm = createCredentialsManager()

        val seedManager = PendingUpgradeManager(cm, STUB_CHECK, clock = TestClock(eightDaysAgo))
        seedManager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)

        val manager = PendingUpgradeManager(cm, STUB_CHECK, clock = Clock.System)
        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        assertIs<PendingUpgradeState.ShowDialog>(manager.state.value)

        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        val state = assertIs<PendingUpgradeState.ShowDialog>(manager.state.value)
        assertTrue(state.upgradeUrl.startsWith("https://test.homebase.id/owner/data-upgrade"))
    }

    @Test
    fun before7Days_isSnackbarNotDialog() = runTest {
        val sixDaysAgo = Clock.System.now() - 6.days
        val cm = createCredentialsManager()

        val seedManager = PendingUpgradeManager(cm, STUB_CHECK, clock = TestClock(sixDaysAgo))
        seedManager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)

        val manager = PendingUpgradeManager(cm, STUB_CHECK, clock = Clock.System)
        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        assertIs<PendingUpgradeState.ShowCard>(manager.state.value)
    }

    @Test
    fun laterPutsTheCardAwayForThisRunButNotTheDialog() = runTest {
        val start = Clock.System.now()
        var now = start
        val clock = object : Clock {
            override fun now(): Instant = now
        }
        val cm = createCredentialsManager()
        val manager = PendingUpgradeManager(cm, STUB_CHECK, clock = clock)
        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)

        manager.later()
        assertIs<PendingUpgradeState.PutOff>(manager.state.value)
        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        assertIs<PendingUpgradeState.PutOff>(manager.state.value)

        now = start + 7.days
        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        assertIs<PendingUpgradeState.ShowDialog>(manager.state.value)

        // The next app start
        now = start
        val restarted = PendingUpgradeManager(cm, STUB_CHECK, clock = clock)
        restarted.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        assertIs<PendingUpgradeState.ShowCard>(restarted.state.value)
    }

    @Test
    fun dialogEscalatesWhenInjectedClockCrosses7Days() = runTest {
        val start = Clock.System.now()
        val cm = createCredentialsManager()
        var now = start
        val clock = object : Clock {
            override fun now(): Instant = now
        }
        val manager = PendingUpgradeManager(cm, STUB_CHECK, clock = clock)

        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        assertIs<PendingUpgradeState.ShowCard>(manager.state.value)

        now = start + 7.days - 1.seconds
        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        assertIs<PendingUpgradeState.ShowCard>(manager.state.value)

        now = start + 7.days
        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        assertIs<PendingUpgradeState.ShowDialog>(manager.state.value)
    }

    @Test
    fun upgradeNotRequired_afterDialog_clearsAndRestartsFirstSeen() = runTest {
        val eightDaysAgo = Clock.System.now() - 8.days
        val cm = createCredentialsManager()

        val seedManager = PendingUpgradeManager(cm, STUB_CHECK, clock = TestClock(eightDaysAgo))
        seedManager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)

        val manager = PendingUpgradeManager(cm, STUB_CHECK, clock = Clock.System)
        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        assertIs<PendingUpgradeState.ShowDialog>(manager.state.value)

        manager.onUpgradeCheckResult(UpgradeStatus.NONE)
        assertIs<PendingUpgradeState.None>(manager.state.value)

        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        val state = assertIs<PendingUpgradeState.ShowCard>(manager.state.value)
        assertTrue(state.upgradeUrl.startsWith("https://test.homebase.id/owner/data-upgrade"))
    }

    @Test
    fun upgradeRunning_emitsUpgradeRunningState() = runTest {
        val cm = createCredentialsManager()
        val manager = PendingUpgradeManager(cm, STUB_CHECK)
        manager.onUpgradeCheckResult(UpgradeStatus.RUNNING)

        assertIs<PendingUpgradeState.UpgradeRunning>(manager.state.value)
    }

    @Test
    fun upgradeRunning_clearsWhenNone() = runTest {
        val cm = createCredentialsManager()
        val manager = PendingUpgradeManager(cm, STUB_CHECK)
        manager.onUpgradeCheckResult(UpgradeStatus.RUNNING)
        assertIs<PendingUpgradeState.UpgradeRunning>(manager.state.value)

        manager.onUpgradeCheckResult(UpgradeStatus.NONE)
        assertIs<PendingUpgradeState.None>(manager.state.value)
    }

    @Test
    fun upgradeRunning_overridesShowDialog() = runTest {
        val eightDaysAgo = Clock.System.now() - 8.days
        val cm = createCredentialsManager()

        val seedManager = PendingUpgradeManager(cm, STUB_CHECK, clock = TestClock(eightDaysAgo))
        seedManager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)

        val manager = PendingUpgradeManager(cm, STUB_CHECK, clock = Clock.System)
        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)
        assertIs<PendingUpgradeState.ShowDialog>(manager.state.value)

        manager.onUpgradeCheckResult(UpgradeStatus.RUNNING)
        assertIs<PendingUpgradeState.UpgradeRunning>(manager.state.value)
    }

    @Test
    fun upgradeUrl_includesReturnUrl_whenProvided() = runTest {
        val cm = createCredentialsManager()
        val manager = PendingUpgradeManager(
            cm, STUB_CHECK,
            dataUpgradeReturnUrl = { "homebase-fchat://data-upgrade-callback" },
        )
        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)

        val state = assertIs<PendingUpgradeState.ShowCard>(manager.state.value)
        assertTrue(state.upgradeUrl.contains("?returnUrl=homebase-fchat"))
    }

    @Test
    fun upgradeUrl_omitsReturnUrl_whenEmpty() = runTest {
        val cm = createCredentialsManager()
        val manager = PendingUpgradeManager(cm, STUB_CHECK, dataUpgradeReturnUrl = { "" })
        manager.onUpgradeCheckResult(UpgradeStatus.REQUIRED)

        val state = assertIs<PendingUpgradeState.ShowCard>(manager.state.value)
        assertEquals("https://test.homebase.id/owner/data-upgrade", state.upgradeUrl)
    }

    @Test
    fun aCheckJustStartedForTheSameSignInIsLeftAlone() = runTest {
        var asked = 0
        val answers = mutableListOf<CompletableDeferred<UpgradeStatus>>()
        val clock = TestClock(Clock.System.now())
        val manager = PendingUpgradeManager(createCredentialsManager(), { asked++; CompletableDeferred<UpgradeStatus>().also { answers += it }.await() }, clock = clock)

        manager.checkUnlessJustStarted(this, "token")
        runCurrent()
        manager.checkUnlessJustStarted(this, "token")
        runCurrent()
        assertEquals(1, asked)

        manager.checkUnlessJustStarted(this, "another token")
        runCurrent()
        assertEquals(2, asked)

        clock.fixedInstant += 1.minutes
        manager.checkUnlessJustStarted(this, "another token")
        runCurrent()
        assertEquals(3, asked, "stuck since a minute")

        manager.checkUnlessJustStarted(backgroundScope, "another token")
        runCurrent()
        assertEquals(4, asked, "a new screen doesn't count on one that ends with the old screen")

        manager.checkAnew(this)
        runCurrent()
        assertEquals(5, asked, "back from the upgrade, an answer from before it won't do")

        answers.last().complete(UpgradeStatus.REQUIRED)
        runCurrent()
        assertIs<PendingUpgradeState.ShowCard>(manager.state.value)
        manager.checkUnlessJustStarted(this, "another token")
        runCurrent()
        assertEquals(6, asked, "one that's done doesn't count")
        answers.last().complete(UpgradeStatus.NONE)
    }
}
