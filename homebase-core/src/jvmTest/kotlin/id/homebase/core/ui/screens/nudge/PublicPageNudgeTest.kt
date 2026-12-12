package id.homebase.core.ui.screens.nudge

import id.homebase.api.client.storage.HostingProvider
import id.homebase.api.client.storage.StorageUsage
import id.homebase.api.storage.SharedPreferences
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class PublicPageNudgeTest {
    private val raven = HostingProvider("Raven Hosting", "https://ravenhosting.cloud/upgrade?id=frodo.me&host=p.example")
    private val off = StorageUsage(publicWebPresence = false, hostingProvider = raven)

    private var now = Instant.fromEpochMilliseconds(1_800_000_000_000)
    private val clock = object : Clock {
        override fun now() = now
    }
    private val snooze = NudgeSnooze("test", clock)
    private val frodo = "frodo.me"
    private val sam = "sam.me"

    @AfterTest
    fun tearDown() {
        for (identity in listOf(frodo, sam)) {
            SharedPreferences.remove("nudge_test_${identity}_dismissals")
            SharedPreferences.remove("nudge_test_${identity}_snoozed_until_ms")
        }
    }

    @Test
    fun onlyAPageThatIsOffWithSomewhereToGoHasAProvider() {
        assertEquals(raven, off.publicPageProvider())
        assertNull(off.copy(publicWebPresence = true).publicPageProvider())
        // A server from before plans, or one that doesn't say
        assertNull((null as StorageUsage?).publicPageProvider())
        assertNull(off.copy(publicWebPresence = null).publicPageProvider())
        assertNull(off.copy(hostingProvider = null).publicPageProvider())
        assertNull(off.copy(hostingProvider = raven.copy(upgradeUrl = null)).publicPageProvider())
    }

    @Test
    fun notNowPutsItOffForThirtyDays() {
        assertFalse(snooze.isSnoozed(frodo))
        snooze.dismiss(frodo)
        now += 29.days
        assertTrue(snooze.isSnoozed(frodo))
        now += 1.days
        assertFalse(snooze.isSnoozed(frodo))
    }

    @Test
    fun theThirdNotNowIsForGood() {
        repeat(3) {
            snooze.dismiss(frodo)
            now += 31.days
        }
        assertTrue(snooze.isSnoozed(frodo))
    }

    @Test
    fun eachIdentityHasItsOwn() {
        snooze.dismiss(frodo)
        assertFalse(snooze.isSnoozed(sam))
    }
}
