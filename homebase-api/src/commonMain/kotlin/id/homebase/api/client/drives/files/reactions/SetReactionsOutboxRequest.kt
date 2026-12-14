package id.homebase.api.client.drives.files.reactions

import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.common.OdinId
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/**
 * Declarative reaction state for one scope of a file (an event's RSVP, one
 * Groodle slot, a poll): every reaction in [remove] is deleted, then every one
 * in [add] is added. A retried or replayed row converges on the same server
 * state instead of flipping like a toggle.
 */
@Serializable
data class SetReactionsOutboxRequest(
    val driveId: Uuid,
    val fileId: Uuid,
    val add: List<String>,
    val remove: List<String>,
    val recipients: List<OdinId>,
    /** The file on another identity the state is applied to; when set, [driveId] and [fileId] are informational. */
    val peer: PeerReactionTarget? = null,
    val fileSystemType: FileSystemType? = null,
    /** The mini app whose sign-in sends it; null for this app. A [peer] row goes only with the app it names. */
    val app: String? = null,
)

@Serializable
data class PeerReactionTarget(
    val odinId: OdinId,
    val driveId: Uuid,
    val globalTransitId: Uuid,
)
