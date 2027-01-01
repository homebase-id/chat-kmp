package id.homebase.core.security

import id.homebase.api.client.mail.DnsLookupRecordStatus
import id.homebase.api.client.mail.MailAppHealth
import id.homebase.api.client.security.DnsHealth
import id.homebase.api.client.security.RecoveryInfo
import id.homebase.api.client.security.ShardRequest
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

enum class SecurityHintLevel { Dot, Card }

/** Where a problem is fixed, which is what its hint opens. */
enum class SecurityPlace { Security, YourDomain, Email }

/** What the owner should fix, the most pressing first: only the first gets the card. */
enum class SecurityHint(val level: SecurityHintLevel, val place: SecurityPlace = SecurityPlace.Security) {
    FriendWaiting(SecurityHintLevel.Card),
    RecoveryNeedsLogin(SecurityHintLevel.Card),
    RecoveryNotPossible(SecurityHintLevel.Card),
    RecoveryEmailNotVerified(SecurityHintLevel.Card),
    DomainBroken(SecurityHintLevel.Card, SecurityPlace.YourDomain),
    EmailBroken(SecurityHintLevel.Card, SecurityPlace.Email),
    RecoveryNotSetUp(SecurityHintLevel.Dot),
    PhraseNeverStored(SecurityHintLevel.Dot),
    PasswordOld(SecurityHintLevel.Dot),
    PhraseOld(SecurityHintLevel.Dot),
    RecoveryEmailOld(SecurityHintLevel.Dot),
    DnssecIncomplete(SecurityHintLevel.Dot, SecurityPlace.YourDomain),
}

/** The server's own limit, 6 months of 30 days (`GetSecurityNeedsAttentionStatus`). */
private val VERIFIED_FOR = 180.days

private fun isOld(verifiedMs: Long, now: Instant) = now - Instant.fromEpochMilliseconds(verifiedMs) > VERIFIED_FOR

/** The server says not recoverable until it has asked the trusted people that are set up now, which it does once a month. */
internal val RecoveryInfo.isRiskCurrent: Boolean
    get() = recoveryRisk?.healthLastChecked.let { it != null && it >= (configurationUpdated ?: 0) }

fun RecoveryInfo.hints(now: Instant): Set<SecurityHint> = buildSet {
    if (dealNeedsDealing) add(SecurityHint.RecoveryNeedsLogin)
    if (!isConfigured) add(SecurityHint.RecoveryNotSetUp)
    else if (recoveryRisk?.isRecoverable == false && isRiskCurrent) add(SecurityHint.RecoveryNotPossible)

    val emailVerified = emailLastVerified?.takeIf { it > 0 && !email.isNullOrBlank() }
    if (emailVerified == null) add(SecurityHint.RecoveryEmailNotVerified)
    else if (isOld(emailVerified, now)) add(SecurityHint.RecoveryEmailOld)

    if (isOld(status.passwordLastVerified, now)) add(SecurityHint.PasswordOld)
    if (!hasRecoveryKeyBeenViewed) add(SecurityHint.PhraseNeverStored)
    else if (isOld(status.recoveryKeyLastVerified, now)) add(SecurityHint.PhraseOld)
}

fun List<ShardRequest>.hints(): Set<SecurityHint> = if (isEmpty()) emptySet() else setOf(SecurityHint.FriendWaiting)

/** The domain's name servers didn't answer, which the server reports as records that aren't valid. */
internal val DnsHealth.lookupFailed: Boolean
    get() = records.isNotEmpty() && records.all { it.status == DnsLookupRecordStatus.NoAuthoritativeNameServer || it.status == DnsLookupRecordStatus.Unknown }

fun DnsHealth.hints(): Set<SecurityHint> = when {
    (!recordsAreValid && !lookupFailed) || dnssec.breaksResolution -> setOf(SecurityHint.DomainBroken)
    dnssec.needsAttention -> setOf(SecurityHint.DnssecIncomplete)
    else -> emptySet()
}

/** Not its DNSSEC, which is the domain's. */
fun MailAppHealth.hints(): Set<SecurityHint> =
    if (activated && (brokenRecords.isNotEmpty() || errors.isNotEmpty())) setOf(SecurityHint.EmailBroken) else emptySet()
