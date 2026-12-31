package id.homebase.core.security

import id.homebase.api.client.security.RecoveryInfo
import id.homebase.api.client.security.RecoveryRisk
import id.homebase.api.client.security.ShardRequest
import id.homebase.api.client.security.VerificationStatus
import id.homebase.api.common.OdinId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** One test per row of the hint table. */
class SecurityHintsTest {

    private val now = Instant.parse("2026-12-31T12:00:00Z")
    private fun ago(days: Int) = (now - days.days).toEpochMilliseconds()

    private val healthy = RecoveryInfo(
        isConfigured = true,
        email = "frodo@example.com",
        emailLastVerified = ago(10),
        status = VerificationStatus(passwordLastVerified = ago(10), recoveryKeyLastVerified = ago(10)),
        recoveryRisk = RecoveryRisk(isRecoverable = true),
        hasRecoveryKeyBeenViewed = true,
    )

    @Test
    fun nothingWrongRaisesNothing() {
        assertEquals(emptySet(), healthy.hints(now))
        assertEquals(emptySet(), emptyList<ShardRequest>().hints())
    }

    @Test
    fun aVerificationIsOldOnlyAfterSixMonths() {
        val atTheLimit = healthy.copy(status = VerificationStatus(ago(180), ago(180)), emailLastVerified = ago(180))
        assertEquals(emptySet(), atTheLimit.hints(now))
        val past = healthy.copy(status = VerificationStatus(ago(181), ago(181)), emailLastVerified = ago(181))
        assertEquals(setOf(SecurityHint.PasswordOld, SecurityHint.PhraseOld, SecurityHint.RecoveryEmailOld), past.hints(now))
    }

    @Test
    fun aPasswordOrPhraseNeverVerifiedCountsAsOld() =
        assertEquals(setOf(SecurityHint.PasswordOld, SecurityHint.PhraseOld), healthy.copy(status = VerificationStatus()).hints(now))

    @Test
    fun aPhraseNeverStoredSaysOnlyThat() = assertEquals(
        setOf(SecurityHint.PhraseNeverStored),
        healthy.copy(hasRecoveryKeyBeenViewed = false, status = VerificationStatus(ago(10), 0)).hints(now),
    )

    @Test
    fun recoveryNeverSetUpIsNotRecoveryThatFails() =
        assertEquals(setOf(SecurityHint.RecoveryNotSetUp), healthy.copy(isConfigured = false, recoveryRisk = null).hints(now))

    @Test
    fun recoveryThatWouldNotWork() =
        assertEquals(setOf(SecurityHint.RecoveryNotPossible), healthy.copy(recoveryRisk = RecoveryRisk(isRecoverable = false)).hints(now))

    @Test
    fun aRecoveryEmailMissingOrNotVerified() {
        assertEquals(setOf(SecurityHint.RecoveryEmailNotVerified), healthy.copy(emailLastVerified = null).hints(now))
        assertEquals(setOf(SecurityHint.RecoveryEmailNotVerified), healthy.copy(email = null).hints(now))
        assertEquals(setOf(SecurityHint.RecoveryEmailNotVerified), healthy.copy(email = "", emailLastVerified = null).hints(now))
    }

    @Test
    fun aRecoveryThatNeedsThePasswordOnceMore() =
        assertEquals(setOf(SecurityHint.RecoveryNeedsLogin), healthy.copy(dealNeedsDealing = true).hints(now))

    @Test
    fun aFriendWaiting() =
        assertEquals(setOf(SecurityHint.FriendWaiting), listOf(ShardRequest(Uuid.random(), OdinId("sam.dotyou.cloud"))).hints())

    @Test
    fun theTableSetsTheLevels() {
        val dots = setOf(
            SecurityHint.PasswordOld, SecurityHint.PhraseOld, SecurityHint.RecoveryEmailOld,
            SecurityHint.PhraseNeverStored, SecurityHint.RecoveryNotSetUp,
        )
        assertEquals(dots, SecurityHint.entries.filter { it.level == SecurityHintLevel.Dot }.toSet())
    }
}
