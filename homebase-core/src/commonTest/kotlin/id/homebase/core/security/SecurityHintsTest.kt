package id.homebase.core.security

import id.homebase.api.client.mail.MailAppHealth
import id.homebase.api.client.mail.MailDnsRecord
import id.homebase.api.client.mail.MailDnssecHealth
import id.homebase.api.client.mail.MailHealthSeverity
import id.homebase.api.client.security.DnsHealth
import id.homebase.api.client.security.DnssecHealth
import id.homebase.api.client.security.DnssecStatus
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
    fun recoveryThatWouldNotWork() = assertEquals(
        setOf(SecurityHint.RecoveryNotPossible),
        healthy.copy(configurationUpdated = ago(20), recoveryRisk = RecoveryRisk(isRecoverable = false, healthLastChecked = ago(10))).hints(now),
    )

    @Test
    fun recoveryTheServerHasNotCheckedYetIsNotRecoveryThatFails() {
        val notRecoverable = RecoveryRisk(isRecoverable = false)
        assertEquals(emptySet(), healthy.copy(configurationUpdated = ago(1), recoveryRisk = notRecoverable).hints(now), "never checked")
        assertEquals(
            emptySet(),
            healthy.copy(configurationUpdated = ago(1), recoveryRisk = notRecoverable.copy(healthLastChecked = ago(10))).hints(now),
            "changed since the check",
        )
    }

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

    private fun dns(recordsAreValid: Boolean = true, needsAttention: Boolean = false, breaksResolution: Boolean = false) = DnsHealth(
        recordsAreValid = recordsAreValid,
        dnssec = DnssecHealth(status = DnssecStatus.DsMissing, needsAttention = needsAttention, breaksResolution = breaksResolution),
    )

    @Test
    fun theDomainCarriesTheServersOwnVerdicts() {
        assertEquals(emptySet(), dns().hints())
        assertEquals(setOf(SecurityHint.DnssecIncomplete), dns(needsAttention = true).hints())
        assertEquals(setOf(SecurityHint.DomainBroken), dns(recordsAreValid = false).hints())
        assertEquals(setOf(SecurityHint.DomainBroken), dns(needsAttention = true, breaksResolution = true).hints())
    }

    @Test
    fun emailIsBrokenByItsRecordsOrErrorsNotByWarningsOrDnssec() {
        val works = MailAppHealth(tenantMailEnabled = true, activated = true, severity = MailHealthSeverity.Ok)
        val mx = MailDnsRecord(type = "MX", domain = "frodo.example.com", value = "mail")
        assertEquals(emptySet(), works.hints())
        assertEquals(emptySet(), works.copy(severity = MailHealthSeverity.Warning, warnings = listOf("w")).hints())
        assertEquals(emptySet(), works.copy(severity = MailHealthSeverity.Error, dnssec = MailDnssecHealth(breaksResolution = true)).hints())
        assertEquals(setOf(SecurityHint.EmailBroken), works.copy(brokenRecords = listOf(mx)).hints())
        assertEquals(setOf(SecurityHint.EmailBroken), works.copy(errors = listOf("e")).hints())
        assertEquals(emptySet(), works.copy(activated = false, brokenRecords = listOf(mx)).hints())
    }

    @Test
    fun eachHintOpensWhereItIsFixed() {
        assertEquals(setOf(SecurityHint.DomainBroken, SecurityHint.DnssecIncomplete), SecurityHint.entries.filter { it.place == SecurityPlace.YourDomain }.toSet())
        assertEquals(listOf(SecurityHint.EmailBroken), SecurityHint.entries.filter { it.place == SecurityPlace.Email })
    }

    @Test
    fun theTableSetsTheLevels() {
        val dots = setOf(
            SecurityHint.PasswordOld, SecurityHint.PhraseOld, SecurityHint.RecoveryEmailOld,
            SecurityHint.PhraseNeverStored, SecurityHint.RecoveryNotSetUp, SecurityHint.DnssecIncomplete,
        )
        assertEquals(dots, SecurityHint.entries.filter { it.level == SecurityHintLevel.Dot }.toSet())
    }
}
