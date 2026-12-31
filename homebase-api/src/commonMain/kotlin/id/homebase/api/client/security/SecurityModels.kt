package id.homebase.api.client.security

import id.homebase.api.client.mail.MailDnsRecord
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.UuidSerializer
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

// Mirrors odin-core's RecoveryInfo and DnsHealthResult. A field a verdict rests on has no default: a reply without it
// fails to decode, and the app says it couldn't check, rather than reading as healthy or broken.

@Serializable
data class RecoveryInfo(
    /** Whether recovery was ever set up. */
    val isConfigured: Boolean,
    /** When the trusted people were last set up or changed. */
    val configurationUpdated: Long? = null,
    val email: String? = null,
    val emailLastVerified: Long? = null,
    val usesAutomaticRecovery: Boolean = false,
    val status: VerificationStatus,
    /** Null when recovery isn't set up. */
    val recoveryRisk: RecoveryRisk? = null,
    val hasRecoveryKeyBeenViewed: Boolean,
    /** The recovery can't use the recovery email as it is; the owner's next password login repairs it. */
    val dealNeedsDealing: Boolean = false,
)

/** In ms since 1970; 0 is never. */
@Serializable
data class VerificationStatus(
    val passwordLastVerified: Long = 0,
    val recoveryKeyLastVerified: Long = 0,
)

@Serializable
data class RecoveryRisk(
    val isRecoverable: Boolean,
    val validShardCount: Int = 0,
    val minRequired: Int = 0,
    val riskLevel: RecoveryRiskLevel = RecoveryRiskLevel.Unknown,
    val players: List<TrustedPerson> = emptyList(),
    /** Null when the server hasn't checked yet. */
    val healthLastChecked: Long? = null,
)

@Serializable
enum class RecoveryRiskLevel { Unknown, Low, Moderate, High, Critical }

/** Someone who holds a piece of the recovery. */
@Serializable
data class TrustedPerson(
    val player: ShardPlayer,
    val isValid: Boolean = false,
    val isMissing: Boolean = false,
    /** False when they may hold the piece but can't hand it over. */
    val isConnected: Boolean? = null,
)

@Serializable
data class ShardPlayer(val odinId: OdinId)

/** Someone recovering their account, waiting for this owner to release the piece they hold. */
@Serializable
data class ShardRequest(
    @Serializable(with = UuidSerializer::class)
    val shardId: Uuid,
    val dealer: OdinId,
    val created: Long = 0,
)

@Serializable
data class AccountStatus(
    /** In ms since 1970; null when no deletion is scheduled. */
    val plannedDeletionDate: Long? = null,
)

@Serializable
data class DnsHealth(
    /** The records the domain can't do without, and its email's when it has email: two lists of the server's. */
    val records: List<MailDnsRecord> = emptyList(),
    val mailRecords: List<MailDnsRecord> = emptyList(),
    val recordsAreValid: Boolean,
    val optionalRecords: List<OptionalDnsRecord> = emptyList(),
    val dnssec: DnssecHealth,
)

@Serializable
data class OptionalDnsRecord(
    val name: String = "",
    val domain: String = "",
    val status: OptionalDnsRecordStatus = OptionalDnsRecordStatus.Unknown,
)

@Serializable
enum class OptionalDnsRecordStatus { Unknown, Success, NotSet, PointsElsewhere }

@Serializable
data class DnssecHealth(
    val status: DnssecStatus = DnssecStatus.Unknown,
    /** The domain this one gets its DNSSEC from, when it has no zone of its own. */
    val enclosingZone: String? = null,
    val enclosingZoneStatus: DnssecStatus? = null,
    val needsAttention: Boolean,
    val lookupFailed: Boolean = false,
    /** A DS that matches no key: validating resolvers refuse the whole domain. */
    val breaksResolution: Boolean,
    val dsToPublish: List<DsRecord> = emptyList(),
    val parentDsRecords: List<DsRecord> = emptyList(),
)

@Serializable
enum class DnssecStatus { Unknown, Inherited, ZoneUnsigned, ParentUnsigned, DsMissing, DsMismatch, Secure }

@Serializable
data class DsRecord(
    val keyTag: Int = 0,
    val algorithm: Int = 0,
    val digestType: Int = 0,
    val digest: String = "",
) {
    /** As a registrar asks for it. */
    val text: String get() = "$keyTag $algorithm $digestType $digest"
}
