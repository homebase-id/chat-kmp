package id.homebase.api.client.drives.files.reactions

import id.homebase.api.common.OdinId
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/**
 * Declarative reaction state for one scope of a file (an event's RSVP, one
 * Groodle slot, a poll): every reaction in [remove] is deleted, then every one
 * in [add] is added. Both halves are idempotent, so a retried or replayed row
 * converges on the same server state instead of flipping like a toggle.
 *
 * [peer], when set, is the original the file is a copy of; the same state is applied there first.
 */
@Serializable
data class SetReactionsOutboxRequest(
    val driveId: Uuid,
    val fileId: Uuid,
    val add: List<String>,
    val remove: List<String>,
    val recipients: List<OdinId>,
    val peer: PeerReactionTarget? = null,
)

// Group-reaction recipients get the file named by the SENDER's drive alias. A feed copy's alias names the
// author's feed drive, where their post isn't, so a reaction on it has to name the author's channel itself.
@Serializable
data class PeerReactionTarget(
    val odinId: OdinId,
    val driveId: Uuid,
    val globalTransitId: Uuid,
)
