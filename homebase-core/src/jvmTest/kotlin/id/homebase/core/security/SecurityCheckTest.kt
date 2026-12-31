package id.homebase.core.security

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.mail.MailProvider
import id.homebase.api.client.security.SecurityProvider
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.storage.SharedPreferences
import id.homebase.core.ui.screens.security.FRODO
import id.homebase.core.ui.screens.security.SAM
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class SecurityCheckTest {

    private val start = Instant.parse("2026-12-31T12:00:00Z")

    // What the server says, changed by each test.
    @Volatile private var emailVerified = true
    @Volatile private var friends = 0
    @Volatile private var recordsAreValid = true
    @Volatile private var mailRecordsWork = true
    @Volatile private var mailActivated = true
    @Volatile private var mailEndedAt: Instant? = null
    @Volatile private var status = HttpStatusCode.OK
    @Volatile private var offline = false
    @Volatile private var refuses: String? = null
    @Volatile private var slowPart: String? = null
    @Volatile private var gate: CompletableDeferred<Unit>? = null

    private val asked = mutableListOf<String>()
    private fun checks() = synchronized(asked) { asked.count { it.startsWith("recovery-info") } }

    private val credentials = CredentialsManager()

    private suspend fun signIn(identity: OdinId) =
        credentials.setActiveCredentials(ApiCredentials.create(identity, "chat", SecureByteArray(ByteArray(16))))

    @AfterTest
    fun tearDown() {
        for (identity in listOf(FRODO, SAM)) {
            for (nudge in listOf("security", "security_friend")) SharedPreferences.remove("nudge_${nudge}_${identity.domainName}_snoozed_until_ms")
        }
    }

    private fun client(scope: TestScope) = HttpClient(MockEngine { request ->
        val path = request.url.encodedPath
        synchronized(asked) { asked += path.substringAfterLast('/') + request.url.encodedQuery.let { if (it.isEmpty()) "" else "?$it" } }
        if (slowPart?.let { path.endsWith(it) } != false) gate?.await()
        if (offline) throw IOException("offline")
        val now = (start.toEpochMilliseconds() + scope.testScheduler.currentTime)
        respond(
            when {
                path.endsWith("recovery-info") -> """{ "isConfigured": true, "email": "a@b.c", "emailLastVerified": ${if (emailVerified) now else 0},
                    "status": { "passwordLastVerified": $now, "recoveryKeyLastVerified": $now }, "hasRecoveryKeyBeenViewed": true, "recoveryRisk": { "isRecoverable": true } }"""
                path.endsWith("shard-request-list") -> List(friends) { """{ "shardId": "00000000-0000-0000-0000-00000000000$it", "dealer": "sam.dotyou.cloud" }""" }.joinToString(",", "[", "]")
                path.endsWith("dns/status") -> """{ "records": [], "recordsAreValid": $recordsAreValid, "dnssec": { "status": "secure", "needsAttention": false, "breaksResolution": false } }"""
                path.endsWith("mail/status") -> """{ "tenantMailEnabled": true, "mailboxProvisioned": true, "activated": $mailActivated, "emailAllowed": ${mailEndedAt == null}, "emailEndsAt": ${mailEndedAt?.toEpochMilliseconds()} }"""
                path.endsWith("mail/health") -> """{ "activated": true, "severity": "ok", "errors": ${if (mailRecordsWork) "[]" else "[\"relay\"]"} }"""
                else -> "{}"
            },
            if (refuses?.let { path.endsWith(it) } == true) HttpStatusCode.InternalServerError else status,
        )
    })

    private fun TestScope.check(emailSignedIn: Boolean = false): SecurityCheck {
        val http = client(this)
        val clock = object : Clock {
            override fun now() = start + Duration.parse("${testScheduler.currentTime}ms")
        }
        return SecurityCheck(credentials.credentialsFlow, SecurityProvider(http, credentials), MailProvider(http, credentials), { emailSignedIn }, clock, backgroundScope)
    }

    // The requests run on real threads, so their answers take real time while the check's own clock stands still.
    private fun TestScope.settle(done: () -> Boolean = { true }) {
        val until = System.nanoTime() + 5_000_000_000
        do {
            runCurrent()
            Thread.sleep(20)
        } while (!done() && System.nanoTime() < until)
        repeat(5) {
            runCurrent()
            Thread.sleep(20)
        }
    }

    private fun TestScope.pass(time: Duration) {
        advanceTimeBy(time)
        settle()
    }

    @Test
    fun itChecksOnOpeningAndEveryTwelveHoursWhileOpen() = runTest {
        signIn(FRODO)
        val check = check()
        settle()
        assertEquals(0, checks(), "not before the app is open")

        check.onAppOpen()
        settle { checks() == 1 }
        pass(11.hours + 59.minutes)
        assertEquals(1, checks())

        emailVerified = false
        pass(2.minutes)
        assertEquals(2, checks())
        assertEquals(SecurityHint.RecoveryEmailNotVerified, check.hints.value.card)
        assertEquals(emptyList(), asked.filter { "live=true" in it }, "only the page asks live")
    }

    @Test
    fun theFirstCheckLetsTheAppStartAndOneClosedByThenAsksNothing() = runTest {
        signIn(FRODO)
        val check = check()
        check.onAppOpen(firstCheckAfter = 10.seconds)
        pass(9.seconds)
        check.onAppClosed()
        pass(1.hours)
        assertEquals(0, checks())

        check.onAppOpen(firstCheckAfter = 10.seconds)
        pass(11.seconds)
        settle { checks() == 1 }
        assertEquals(1, checks())
    }

    @Test
    fun emailNeverSetUpIsNotAskedHowItWorks() = runTest {
        mailActivated = false
        signIn(FRODO)
        val check = check(emailSignedIn = true)
        check.onAppOpen()
        settle { "status" in asked && checks() == 1 }
        assertEquals(false, "health" in asked)
    }

    @Test
    fun comingBackChecksOnlyWhenTheLastIsOverTwelveHoursOld() = runTest {
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { checks() == 1 }

        check.onAppClosed()
        pass(6.hours)
        check.onAppOpen()
        settle()
        assertEquals(1, checks())

        check.onAppClosed()
        pass(30.hours)
        assertEquals(1, checks(), "nothing while it isn't open")
        check.onAppOpen()
        settle { checks() == 2 }
        assertEquals(2, checks())
    }

    @Test
    fun aRefusedCheckRaisesNothingAndWaitsForTheNext() = runTest {
        status = HttpStatusCode.Forbidden
        emailVerified = false
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { checks() == 1 }
        assertEquals(emptySet(), check.hints.value.all)
        pass(2.hours)
        assertEquals(1, checks())
    }

    @Test
    fun aCheckThatNeverReachedTheServerIsTriedAgainSooner() = runTest {
        offline = true
        emailVerified = false
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { checks() == 1 }
        assertEquals(emptySet(), check.hints.value.all)

        offline = false
        pass(61.minutes)
        assertEquals(setOf(SecurityHint.RecoveryEmailNotVerified), check.hints.value.all)
    }

    @Test
    fun aLaterCheckThatFailsAlsoWaitsBeforeTheNext() = runTest {
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { checks() == 1 }

        offline = true
        pass(12.hours + 1.minutes)
        assertEquals(2, checks())
        pass(1.hours)
        assertEquals(3, checks())
    }

    @Test
    fun onePartThatFailsLeavesTheOthersAnswers() = runTest {
        refuses = "dns/status"
        recordsAreValid = false
        friends = 1
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { check.hints.value.all.isNotEmpty() }
        assertEquals(setOf(SecurityHint.FriendWaiting), check.hints.value.all)
    }

    @Test
    fun aPartThatFailedIsAskedAgainOnItsOwn() = runTest {
        refuses = "shard-request-list"
        friends = 1
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { checks() == 1 }
        assertEquals(emptySet(), check.hints.value.all)

        refuses = null
        pass(61.minutes)
        settle { check.hints.value.all.isNotEmpty() }
        assertEquals(setOf(SecurityHint.FriendWaiting), check.hints.value.all)
        assertEquals(1, checks(), "the rest was answered")
        pass(2.hours)
        assertEquals(2, asked.count { it == "shard-request-list" })
    }

    @Test
    fun whatArrivedStaysWhenTheAppClosesBeforeTheRest() = runTest {
        slowPart = "dns/status"
        gate = CompletableDeferred()
        friends = 1
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { check.hints.value.all.isNotEmpty() }
        check.onAppClosed()
        settle()
        assertEquals(setOf(SecurityHint.FriendWaiting), check.hints.value.all)
    }

    @Test
    fun onlyTheMostPressingGetsTheCardAndTheRestStayDots() = runTest {
        recordsAreValid = false
        emailVerified = false
        friends = 1
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { check.hints.value.card != null }
        assertEquals(SecurityHint.FriendWaiting, check.hints.value.card)
        assertEquals(true, check.hints.value.at(SecurityPlace.YourDomain))
        assertEquals(true, check.hints.value.inSettings)
    }

    @Test
    fun laterHidesTheCardForAWeekAndTheDotStays() = runTest {
        emailVerified = false
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { check.hints.value.card != null }

        check.later()
        assertNull(check.hints.value.card)
        assertEquals(true, check.hints.value.at(SecurityPlace.Security))
        repeat(13) { pass(12.hours) }
        assertNull(check.hints.value.card)
        repeat(2) { pass(12.hours) }
        assertEquals(SecurityHint.RecoveryEmailNotVerified, check.hints.value.card)
    }

    @Test
    fun aFriendWhoAsksAfterLaterStillGetsTheCardUntilItIsPutOffToo() = runTest {
        emailVerified = false
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { check.hints.value.card != null }
        check.later()
        assertNull(check.hints.value.card)

        friends = 1
        pass(12.hours + 1.minutes)
        settle { check.hints.value.card != null }
        assertEquals(SecurityHint.FriendWaiting, check.hints.value.card)
        check.later()
        assertNull(check.hints.value.card)
        repeat(13) { pass(12.hours) }
        assertNull(check.hints.value.card)
        repeat(2) { pass(12.hours) }
        assertEquals(SecurityHint.FriendWaiting, check.hints.value.card)
    }

    @Test
    fun aFixedProblemGoesAtTheNextCheck() = runTest {
        emailVerified = false
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { check.hints.value.card != null }

        emailVerified = true
        pass(12.hours + 1.minutes)
        assertEquals(emptySet(), check.hints.value.all)
        assertNull(check.hints.value.card)
    }

    @Test
    fun aFixedProblemGoesAtOnceWhenItsPageIsOpened() = runTest {
        emailVerified = false
        recordsAreValid = false
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { check.hints.value.card != null }

        emailVerified = true
        check.recovery()
        assertEquals(setOf(SecurityHint.DomainBroken), check.hints.value.all)
        assertEquals("recovery-info?live=true", asked.last())
        recordsAreValid = true
        check.domain()
        assertEquals(emptySet(), check.hints.value.all)
    }

    @Test
    fun aCheckFromBeforeAPagesAnswerLeavesIt() = runTest {
        friends = 1
        signIn(FRODO)
        val check = check()
        val slow = CompletableDeferred<Unit>().also { gate = it }
        check.onAppOpen()
        settle { "dns/status" in asked || "status" in asked }
        check.requestsLeft(FRODO, emptyList())
        slow.complete(Unit)
        settle { check.hints.value.answered[SecurityPart.Domain] == 1 }
        assertEquals(emptySet(), check.hints.value.all)
    }

    @Test
    fun switchingIdentityClearsTheHintsAndDropsTheOldOnesAnswer() = runTest {
        emailVerified = false
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { check.hints.value.card != null }
        check.later()

        emailVerified = true
        signIn(SAM)
        settle { checks() == 2 }
        assertEquals(SecurityHints(SAM).all, check.hints.value.all)

        // Sam's own answer arrives once Sam is signed out.
        emailVerified = false
        val slow = CompletableDeferred<Unit>().also { gate = it }
        pass(12.hours + 1.minutes)
        credentials.removeActiveCredentials()
        settle()
        slow.complete(Unit)
        settle()
        assertEquals(SecurityHints(), check.hints.value)
    }

    @Test
    fun laterIsPerIdentity() = runTest {
        emailVerified = false
        signIn(FRODO)
        val check = check()
        check.onAppOpen()
        settle { check.hints.value.card != null }
        check.later()
        signIn(SAM)
        settle { check.hints.value.card != null }
        assertEquals(SecurityHint.RecoveryEmailNotVerified, check.hints.value.card)
    }

    @Test
    fun emailIsAskedOnlyWhenItIsSignedInAndStillInThePlan() = runTest {
        mailRecordsWork = false
        signIn(FRODO)
        val without = check(emailSignedIn = false)
        without.onAppOpen()
        settle { checks() == 1 }
        assertEquals(emptySet(), without.hints.value.all)

        val ended = check(emailSignedIn = true)
        mailEndedAt = start - 1.days
        ended.onAppOpen()
        settle { checks() == 2 }
        assertEquals(emptySet(), ended.hints.value.all)

        mailEndedAt = null
        val with = check(emailSignedIn = true)
        with.onAppOpen()
        settle { with.hints.value.all.isNotEmpty() }
        assertEquals(setOf(SecurityHint.EmailBroken), with.hints.value.all)
        assertEquals(false, with.hints.value.inSettings, "its dot is on Email, not on what opens Settings")
    }
}
