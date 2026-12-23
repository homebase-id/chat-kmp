package id.homebase.api.client.connections

import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.DrivePermissionSet
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.encoding.Encoder
import kotlin.uuid.Uuid
import kotlinx.serialization.SerialName

@Serializable
data class OdinIdRequest(
    val odinId: OdinId
)

@Serializable
data class AddCircleMembershipRequest(
    val odinId: OdinId,
    val circleId: Uuid
)

/**
 * Body for the V2 accept-incoming-request endpoint: the circles the accepting user places the
 * new connection into, atomically with the accept. Serialized via [id.homebase.api.serialization.OdinSystemSerializer]
 * (camelCase `circleIds`); the backend's `AcceptConnectionRequestV2.CircleIds` binds it
 * case-insensitively. Empty list = accept without adding to any circle.
 */
@Serializable
data class AcceptConnectionRequestV2(
    val circleIds: List<Uuid> = emptyList()
)

/**
 * Body for `POST /connections/review`: stamps the owner's review and enrols [circleIds] in one
 * atomic call.
 *
 * Additive — it grants the circles named and revokes nothing, and re-sending a circle the contact
 * already holds is a no-op, so the whole call is safe to retry. An empty list is a real review
 * ("chat only"), not a no-op, so it must serialize as `[]` rather than being omitted.
 */
@Serializable
data class ReviewConnectionRequest(
    val odinId: OdinId,
    val circleIds: List<Uuid> = emptyList()
)

/**
 * Body for `POST /connections/requests/send-reviewed`: sends the request and stamps the sender's
 * review of [recipient] in one call. No `connectionRequestOrigin` — the server derives it from the
 * caller.
 */
@Serializable
data class SendReviewedConnectionRequest(
    val recipient: OdinId,
    val message: String? = null,
    val contactData: ContactData? = null,
    val circleIds: List<Uuid> = emptyList()
)

/**
 * Connections that qualify for one of an app's circles but are not in it yet.
 *
 * The backlog exists because assigning a circle to an app does not reach back over contacts the
 * owner already reviewed: a review is a moment, not a standing rule, and at that moment the circle
 * either did not exist or was not the app's.
 *
 * A circle with nothing to offer is omitted, so an empty list means "nothing to do" — no counting.
 */
@Serializable
data class CircleEnrollmentCandidates(
    val circleId: String,
    val circleName: String = "",
    /** Why they qualify, so the UI can say "your reviewed contacts" rather than "some contacts". */
    val grantOn: CircleGrantOn = CircleGrantOn.None,
    val candidates: List<EnrollmentCandidate> = emptyList(),
)

/**
 * One identity that could be added, and the fact that qualifies them.
 *
 * [reviewedAt] rides along because it is the basis of the offer — a list of bare names asks the
 * owner to approve access on trust. Null on a Connect circle, where connecting rather than
 * reviewing is what qualifies.
 */
@Serializable
data class EnrollmentCandidate(
    val odinId: OdinId,
    val reviewedAt: Long? = null,
)

/** Body for `POST /connections/circles/add-many`. */
@Serializable
data class AddManyCircleMembershipRequest(
    val circleId: String,
    val odinIds: List<String> = emptyList(),
)

/**
 * What a bulk enrolment did.
 *
 * Three outcomes rather than one count, because they mean different things: a grant is membership
 * now, a deposit is membership once the connection's peer key is next in scope, and a skip is
 * someone who stopped qualifying between the screen being drawn and the button being pressed.
 */
@Serializable
data class EnrollmentResult(
    val enrolled: Int = 0,
    val deposited: Int = 0,
    val skipped: Int = 0,
    /** Named, because "which three were skipped" is the question an owner actually asks. */
    val outcomes: List<EnrollmentOutcome> = emptyList(),
)

@Serializable
data class EnrollmentOutcome(
    val odinId: OdinId,
    val kind: EnrollmentOutcomeKind = EnrollmentOutcomeKind.Skipped,
    /** On a skip, what refused them; none means already a member. */
    val errorCode: OdinClientErrorCode? = null,
) {
    val refused: Boolean get() = kind == EnrollmentOutcomeKind.Skipped && errorCode != null && errorCode != OdinClientErrorCode.NoErrorCode
}

@Serializable(with = EnrollmentOutcomeKindSerializer::class)
enum class EnrollmentOutcomeKind {
    /** A real circle grant; they are a member now. */
    @SerialName("enrolled")
    Enrolled,

    /** Sealed and recorded; in effect once the connection's peer key is next in scope. */
    @SerialName("deposited")
    Deposited,

    /** Not eligible at the moment of the write. */
    @SerialName("skipped")
    Skipped,
}

@Serializable
data class RevokeCircleMembershipRequest(
    val odinId: OdinId,
    val circleId: Uuid
)

@Serializable
data class GetCircleMembersRequest(
    val circleId: Uuid
)

/**
 * One circle plus its members, from `GET /api/v2/connections/circles/with-members`.
 * The server bundles members so listing circles needs a single round-trip.
 */
@Serializable
data class CircleWithMembers(
    val circle: RedactedCircleDefinition,
    /** Member identities, as domain strings (e.g. "sam.dotyou.cloud"). */
    val members: List<OdinId> = emptyList(),
    /**
     * Identities an app asked to add, whose grant has not landed yet. A **sibling** of [members]
     * and never merged into it — they hold nothing, so listing them as members would claim access
     * that does not exist.
     */
    val pendingMembers: List<PendingCircleMember> = emptyList(),
)

/**
 * A sealed deposit waiting to become a real membership: an app asked for the identity to be added
 * and the grant takes effect the next time they connect.
 */
@Serializable
data class PendingCircleMember(
    val odinId: OdinId,
    /** Epoch-millis the request was deposited. */
    val deposited: Long = 0,
    /** The app that asked. A plain Guid server-side, so hyphenated on the wire. */
    val depositingAppId: Uuid? = null,
)

/**
 * Redacted circle definition. GUID ids arrive as 32-char "N"-format strings (no
 * hyphens), so they are modeled as [String], not Uuid. [created]/[lastUpdated] are
 * epoch-millis. Optional fields may be absent on permission-only circles.
 */
@Serializable
data class RedactedCircleDefinition(
    val id: String,
    val name: String = "",
    val description: String? = null,
    val disabled: Boolean = false,
    val created: Long = 0,
    val lastUpdated: Long = 0,
    val permissions: RedactedPermissionSet? = null,
    val driveGrants: List<RedactedCircleDriveGrant>? = null,
    /** Owning app; null = an owner circle. A plain server-side Guid, so hyphenated on the wire. */
    val appId: Uuid? = null,
    val grantOn: CircleGrantOn = CircleGrantOn.None,
    val designation: CircleDesignation = CircleDesignation.Personal,
    /** Often a multi-codepoint ZWJ sequence — render whole, never substring it. */
    val emoji: String? = null,
    val slug: String? = null,
)

@Serializable
data class DriveGrantRequest(val permissionedDrive: PermissionedDrive)

@Serializable
data class CircleDefinitionUpdate(
    val id: String,
    val name: String,
    val description: String? = null,
    val disabled: Boolean = false,
    val appId: Uuid? = null,
    val slug: String? = null,
    val grantOn: CircleGrantOn = CircleGrantOn.None,
    val designation: CircleDesignation = CircleDesignation.Personal,
    val emoji: String? = null,
    val driveGrants: List<DriveGrantRequest> = emptyList(),
    val permissions: PermissionSet = PermissionSet(),
)

/** The same [slug] returns the same circle; one of another [designation] or [grantOn] is refused. */
@Serializable
data class CreateAppCircleRequest(
    val name: String,
    val slug: String,
    val description: String? = null,
    val emoji: String? = null,
    val driveGrants: List<DriveGrantRequest> = emptyList(),
    val permissions: PermissionSet = PermissionSet(),
    val designation: CircleDesignation = CircleDesignation.Personal,
    val grantOn: CircleGrantOn = CircleGrantOn.None,
)

/**
 * When the owning app wants members enrolled. The app declares, the owner disposes via a per-app
 * toggle; the effective set is declared AND enabled.
 *
 * Nothing on the server reads this yet — the enrollment pipeline is unbuilt — but the field is
 * already served, and it is what lets a client tell an app default circle from a user circle
 * without knowing any GUIDs.
 */
@Serializable(with = CircleGrantOnSerializer::class)
enum class CircleGrantOn {
    /** Manual membership only. Every circle predating the enrollment model is this. */
    @SerialName("none")
    None,

    /** Granted at any connection establishment. Deposit-only: write/react, no read, no keys. */
    @SerialName("connect")
    Connect,

    /** Granted only through the owning app's own consent flow — the vendor case. */
    @SerialName("ownFlowConnect")
    OwnFlowConnect,

    /** Granted when the owner completes the review — the one place read grants may be minted. */
    @SerialName("review")
    Review,
}

/**
 * What kind of relationship a circle represents. Presentation and filtering only; it never
 * participates in ACL evaluation.
 *
 * This app derives contact states from [Personal] circles alone. [Audience] belongs to the app
 * that owns it (feed's subscribers), and [Vendor] is invisible here.
 */
@Serializable
enum class CircleDesignation {
    /** Friends, Family, Emergency Location Access. The default, and what user-created circles are. */
    @SerialName("personal")
    Personal,

    /** Pure capability, no intimacy claim — a feed channel's subscribers. */
    @SerialName("audience")
    Audience,

    /** Vendor and institution grants — write-only in practice. */
    @SerialName("vendor")
    Vendor,

    /** One person, for sharing with them alone: grants nothing and takes one member. */
    @SerialName("individual")
    Individual,
}

@Serializable
data class RedactedCircleDriveGrant(
    val permissionedDrive: RedactedPermissionedDrive? = null,
)

@Serializable
data class RedactedPermissionedDrive(
    val drive: RedactedTargetDrive? = null,
    /** DrivePermission flags as a camelCase string, e.g. "read" or "read,write". */
    val permission: String? = null,
)

@Serializable
data class RedactedTargetDrive(
    val alias: String? = null,
    val type: String? = null,
)

@Serializable
data class CursoredResult<T>(
    val cursor: String? = null,
    val results: List<T> = emptyList()
)

@Serializable
data class RedactedIdentityConnectionRegistration(
    val odinId: OdinId,
    val status: ConnectionStatus,
    val accessGrant: RedactedAccessExchangeGrant? = null,
    val created: Long,
    val lastUpdated: Long,
    val originalContactData: ContactRequestData? = null,
    val introducerOdinId: OdinId? = null,
    val connectionRequestOrigin: ConnectionRequestOrigin,
    val hasVerificationHash: Boolean,
    val rku: Boolean,
    /**
     * When the owner reviewed this contact, epoch-millis; null = never reviewed ("New").
     *
     * The owner's own private judgment — never sent to the peer, and a peer cannot read their own
     * stamp on this identity. Set once: a second review may enrol more circles but leaves the
     * original value, so this is "first vouched for", never "last reviewed".
     */
    val reviewedAt: Long? = null,
)

// ------------------------------------------------------------
// ACCESS GRANTS
// ------------------------------------------------------------

@Serializable
data class RedactedAccessExchangeGrant(
    val isRevoked: Boolean,
    val circleGrants: List<RedactedCircleGrant> = emptyList(),
    val appGrants: Map<Uuid, List<RedactedAppCircleGrant>> = emptyMap(),
    /**
     * Circle-add deposits that haven't converted into a real [circleGrants] entry yet — sealed
     * but not yet actioned by the owner or the contact's server. Standard hyphenated GUIDs (this
     * field is backed by a plain Guid server-side, unlike [RedactedCircleGrant.circleId]).
     */
    val pendingCircleIds: List<Uuid> = emptyList(),
    /**
     * Circles waiting on their owning app to come and finish the enrollment — it holds the drive
     * keys nobody else can source.
     *
     * Deliberately not merged with [pendingCircleIds]: that one resolves on its own when the
     * contact next calls, this one resolves only when an app acts. Processing usually moves an
     * entry from here to there rather than straight to a grant, so it is two steps, not one.
     */
    val awaitingApps: List<AwaitingAppEntry> = emptyList()
)

/**
 * One enrollment waiting on an app to finish it.
 *
 * Names are resolved when the connection is read, not frozen at review time, so a renamed circle
 * or app shows its current name. Every name is nullable and each null means something:
 *
 * - [appId] and [appName] null — an **owner circle**. No app owns it; it waits on the owner.
 * - [circleName] null — the circle was deleted after the review. The entry is still reported so
 *   the owner can see something is stuck rather than seeing nothing.
 * - [appName] null with a non-null [appId] — the app was deleted. Same reasoning.
 */
@Serializable
data class AwaitingAppEntry(
    val circleId: String,
    val circleName: String? = null,
    val appId: String? = null,
    val appName: String? = null,
) {
    /** Dashless, to compare against a circle definition's id. */
    val circleIdHex: String get() = circleId.replace("-", "").lowercase()

    /** True when no app owns this circle, so it is the owner who has to act. */
    val awaitsOwner: Boolean get() = appId.isNullOrBlank()
}

@Serializable
data class RedactedCircleGrant(
    @Serializable(with = GuidIdUuidSerializer::class) val circleId: Uuid,
    val permissionSet: PermissionSet? = null,
    val driveGrants: List<RedactedDriveGrant> = emptyList()
)

@Serializable
data class RedactedAppCircleGrant(
    val appId: Uuid,
    @Serializable(with = GuidIdUuidSerializer::class) val circleId: Uuid,
    val permissionSet: PermissionSet? = null,
    val driveGrants: List<RedactedDriveGrant> = emptyList()
)

/**
 * [RedactedCircleGrant.circleId] and [RedactedAppCircleGrant.circleId] are backed by the server's
 * `GuidId` type, which always serializes as a 32-char hex string with no hyphens (e.g.
 * "550e8400e29b41d4a716446655440000") — unlike a plain Guid, which is always hyphenated. The
 * standard [kotlin.uuid.Uuid] parser only accepts the hyphenated form and throws on this shape.
 */
/**
 * The circle endpoints serve this as a camelCase string; the enrolment endpoints serve the
 * underlying integer. Accept either rather than betting on one and failing the whole response.
 */
object CircleGrantOnSerializer : KSerializer<CircleGrantOn> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("CircleGrantOn", PrimitiveKind.STRING)

    private val byOrdinal = listOf(
        CircleGrantOn.None,
        CircleGrantOn.Connect,
        CircleGrantOn.OwnFlowConnect,
        CircleGrantOn.Review,
    )

    override fun serialize(encoder: Encoder, value: CircleGrantOn) {
        encoder.encodeString(value.name.replaceFirstChar { it.lowercase() })
    }

    override fun deserialize(decoder: Decoder): CircleGrantOn {
        // The element, not decodeString(): the serializer runs strict, so a bare number would
        // throw before we ever saw it.
        val raw = (decoder as? JsonDecoder)?.decodeJsonElement()?.jsonPrimitive?.contentOrNull
            ?: return CircleGrantOn.None
        raw.toIntOrNull()?.let { return byOrdinal.getOrNull(it) ?: CircleGrantOn.None }
        return CircleGrantOn.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
            ?: CircleGrantOn.None
    }
}

/** Same either-shape tolerance as [CircleGrantOnSerializer]; the kinds are 1-based, not 0-based. */
object EnrollmentOutcomeKindSerializer : KSerializer<EnrollmentOutcomeKind> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("EnrollmentOutcomeKind", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: EnrollmentOutcomeKind) {
        encoder.encodeString(value.name.replaceFirstChar { it.lowercase() })
    }

    override fun deserialize(decoder: Decoder): EnrollmentOutcomeKind {
        val raw = (decoder as? JsonDecoder)?.decodeJsonElement()?.jsonPrimitive?.contentOrNull
            ?: return EnrollmentOutcomeKind.Skipped
        raw.toIntOrNull()?.let {
            return when (it) {
                1 -> EnrollmentOutcomeKind.Enrolled
                2 -> EnrollmentOutcomeKind.Deposited
                else -> EnrollmentOutcomeKind.Skipped
            }
        }
        return EnrollmentOutcomeKind.entries.firstOrNull { k -> k.name.equals(raw, ignoreCase = true) }
            ?: EnrollmentOutcomeKind.Skipped
    }
}

object GuidIdUuidSerializer : KSerializer<Uuid> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("GuidIdUuid", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Uuid) {
        encoder.encodeString(value.toString())
    }

    override fun deserialize(decoder: Decoder): Uuid {
        val raw = decoder.decodeString()
        return if (raw.length == 32 && raw.none { it == '-' }) {
            Uuid.parseHex(raw)
        } else {
            Uuid.parse(raw)
        }
    }
}

@Serializable
data class RedactedDriveGrant(
    val permissionedDrive: PermissionedDrive,
    val hasStorageKey: Boolean
)

// ------------------------------------------------------------
// PERMISSIONS
// ------------------------------------------------------------

@Serializable
data class PermissionSet(
    val keys: List<Int> = emptyList()
)

// ------------------------------------------------------------
// DRIVE MODELS
// ------------------------------------------------------------

@Serializable
data class PermissionedDrive(
    val drive: TargetDrive,
    val permission: DrivePermissionSet
)

// ------------------------------------------------------------
// ENUMS (lowercase serialized)
// ------------------------------------------------------------

@Serializable
enum class ConnectionStatus {
    @SerialName("unknown")
    Unknown,

    @SerialName("none")
    None,

    @SerialName("connected")
    Connected,

    @SerialName("blocked")
    Blocked,
}

@Serializable
enum class ConnectionRequestOrigin {

    @SerialName("none")
    None,

    @SerialName("identityOwner")
    IdentityOwner,

    @SerialName("introduction")
    Introduction,

    @SerialName("identityOwnerApp")
    IdentityOwnerApp
}

// ------------------------------------------------------------
// OTHER SUPPORT MODELS
// ------------------------------------------------------------

@Serializable
data class ContactRequestData(
    val placeholder: String? = null
)

// ------------------------------------------------------------
// VERIFICATION / TROUBLESHOOTING
// ------------------------------------------------------------

@Serializable
data class IcrVerificationResult(
    val success: Boolean,
    val message: String? = null
)

@Serializable
data class IcrTroubleshootingInfo(
    val icr: RedactedIdentityConnectionRegistration,
    val circles: List<CircleInfo> = emptyList()
)

@Serializable
data class CircleInfo(
    val circleDefinitionId: Uuid,
    val circleDefinitionName: String,
    val circleDefinitionDriveGrantCount: Int,
    val analysis: CircleAnalysis
)

@Serializable
data class CircleAnalysis(
    val summary: String,
    val isCircleMember: Boolean,
    val permissionKeysAreValid: Boolean,
    val expectedPermissionKeys: RedactedPermissionSet,
    val actualPermissionKeys: RedactedPermissionSet,
    val driveGrantAnalysis: List<DriveGrantInfo> = emptyList()
)

@Serializable
data class RedactedPermissionSet(
    val keys: List<Int> = emptyList()
)

@Serializable
data class DriveGrantInfo(
    val driveName: String,
    val driveGrantIsValid: Boolean,
    val driveIsGranted: Boolean,
    val expectedDrivePermissionSet: Int,
    val actualDrivePermissionSet: Int,
    val encryptedKeyLength: Int,
    val targetDrive: TargetDrive,
    val hasValidEncryptionKey: Boolean,
    val DrivePermissionSetIsValid: Boolean
)