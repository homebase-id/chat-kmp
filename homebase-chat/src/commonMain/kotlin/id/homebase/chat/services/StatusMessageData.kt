package id.homebase.chat.services

import id.homebase.api.common.OdinId
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

@Serializable
class StatusMessageData(
    val statusMessage: StatusMessage,
    val subject: OdinId? = null,

    /** Set on [StatusMessage.ConversationTitleUpdated]: the new name. Null from apps that don't say it. */
    val title: String? = null,

    /** Set on [StatusMessage.ConversationMemberRemoved] when [subject] was an admin until then. */
    val subjectWasAdmin: Boolean? = null,

    /** Set on [StatusMessage.GroupHealRequested]. Carries the canonical group
     *  identity so recipients can detect a divergent local copy and clean up.
     *  Set on [StatusMessage.ConversationMemberAdded]: the group [subject] was added to. */
    val groupHeal: GroupHealInfo? = null,

    /** Set on [StatusMessage.GroupHealLocalCleanup] (local-only). Records which
     *  broken local files the receive-side heal handler hard-deleted. */
    val groupHealCleanup: GroupHealCleanupInfo? = null,

    /** Set on [StatusMessage.PollEnded]. The poll question shown in the system line. */
    val pollQuestion: String? = null,

    /** Set on [StatusMessage.PollEnded]. References the originating poll message. */
    val pollMessageId: Uuid? = null,

    /** Set on [StatusMessage.EmergencyLocateRequested]. The requester's free-text justification. */
    val emergencyLocateExplanation: String? = null,

    /** Set on [StatusMessage.EmergencyLocateRequested]. How far back the requester pulled, in hours. */
    val emergencyLocateWindowHours: Int? = null,

    /** Set on [StatusMessage.EmergencyLocateRequested] when the "Ambush" toggle was on: absolute
     *  epoch ms until which the RECIPIENT's client must not render this message (sender-computed
     *  send-time + 24h; absolute-deadline convention mirrors live-share's liveShareUntilMs).
     *  The sender's own view is never embargoed. */
    val emergencyLocateEmbargoUntilMs: Long? = null,
)

/** Nobody's, for a sender who doesn't know who made the group. Not null: apps that need a creator can't read that message. */
val NO_GROUP_CREATOR = OdinId("unknown.invalid")

@Serializable
data class GroupHealInfo(
    val conversationUniqueId: Uuid,
    /** Or [NO_GROUP_CREATOR]: compare it before using it as a person. */
    val canonicalOriginalAuthor: OdinId,
    val canonicalVersionTag: Uuid?,
    val canonicalTitle: String,
    val canonicalParticipants: List<OdinId>,
    val canonicalAdminFileUniqueId: Uuid,
    val canonicalAdminVersionTag: Uuid?,
    // Nullable for backwards-compat: pre-hardening senders never set this. When
    // present, the receive-side handler can rebuild a fully-formed local admin
    // placeholder (matching content) instead of just deleting the broken row
    // and relying on the originalAuthor fallback.
    val canonicalAdmins: List<OdinId>? = null,
)

@Serializable
data class GroupHealCleanupInfo(
    val cleanedUpMain: Boolean,
    val cleanedUpAdmin: Boolean,
)
