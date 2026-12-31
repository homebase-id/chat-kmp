package id.homebase.core.security

import id.homebase.api.client.security.RecoveryInfo
import id.homebase.api.client.security.ShardRequest
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

enum class SecurityHintLevel { Dot, Card }

/** What the owner should fix, the most pressing first: only the first gets the card. */
enum class SecurityHint(val level: SecurityHintLevel) {
    FriendWaiting(SecurityHintLevel.Card),
    RecoveryNeedsLogin(SecurityHintLevel.Card),
    RecoveryNotPossible(SecurityHintLevel.Card),
    RecoveryEmailNotVerified(SecurityHintLevel.Card),
    RecoveryNotSetUp(SecurityHintLevel.Dot),
    PhraseNeverStored(SecurityHintLevel.Dot),
    PasswordOld(SecurityHintLevel.Dot),
    PhraseOld(SecurityHintLevel.Dot),
    RecoveryEmailOld(SecurityHintLevel.Dot),
}

/** The server's own limit, 6 months of 30 days (`GetSecurityNeedsAttentionStatus`). */
private val VERIFIED_FOR = 180.days

private fun isOld(verifiedMs: Long, now: Instant) = now - Instant.fromEpochMilliseconds(verifiedMs) > VERIFIED_FOR

fun RecoveryInfo.hints(now: Instant): Set<SecurityHint> = buildSet {
    if (dealNeedsDealing) add(SecurityHint.RecoveryNeedsLogin)
    if (!isConfigured) add(SecurityHint.RecoveryNotSetUp)
    else if (recoveryRisk?.isRecoverable == false) add(SecurityHint.RecoveryNotPossible)

    val emailVerified = emailLastVerified?.takeIf { it > 0 && !email.isNullOrBlank() }
    if (emailVerified == null) add(SecurityHint.RecoveryEmailNotVerified)
    else if (isOld(emailVerified, now)) add(SecurityHint.RecoveryEmailOld)

    if (isOld(status.passwordLastVerified, now)) add(SecurityHint.PasswordOld)
    if (!hasRecoveryKeyBeenViewed) add(SecurityHint.PhraseNeverStored)
    else if (isOld(status.recoveryKeyLastVerified, now)) add(SecurityHint.PhraseOld)
}

fun List<ShardRequest>.hints(): Set<SecurityHint> = if (isEmpty()) emptySet() else setOf(SecurityHint.FriendWaiting)
