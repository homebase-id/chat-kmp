package id.homebase.chat.services.convo

import id.homebase.api.common.OdinId
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.MessageUiModel
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Whether [message] brings a chat that is archived or deleted back into the list: the one place that says so, for a
 * message heard live and for one a sync or a start finds on the device.
 *
 * [since] is when the chat was archived or deleted. Null means it was archived before apps kept that time, or that this
 * list hasn't read it: then only a message heard live is known to be new.
 *
 * Only a deleted one-to-one chat comes back. A group is left before it is deleted: whoever still writes there doesn't know yet.
 */
internal fun bringsBack(
    state: ConversationState,
    since: Instant?,
    message: MessageUiModel,
    me: OdinId?,
    isHeardLive: Boolean,
): Boolean = !message.leavesConversationRow && when (state) {
    ConversationState.Archived ->
        if (isHeardLive) !message.isAuthoredBy(me)
        else !message.isFromActiveUser(me) && since != null && message.sqlUserDate > since
    // By our own server's clock, both of them.
    ConversationState.Deleted ->
        me != null && !message.isFromActiveUser(me) && !message.isDeleted && message.isOneToOne(me) && since != null && message.created > since
    else -> false
}

/**
 * Lets a chat be asked for once; each time when it isn't known since when it is away. A load runs on every sync `Stopped`
 * and on every cold start, so a write that never reaches the local row would otherwise be queued again on every pass.
 * Keyed on the time rather than the id alone: archived or deleted again, the chat may come back again. Session-scoped,
 * like `ConversationStream.recoveryAttemptedIds`.
 */
internal class BringBackGate {
    private val fired = mutableMapOf<Uuid, Instant>()

    fun markFired(conversationId: Uuid, since: Instant?): Boolean =
        since == null || fired.put(conversationId, since) != since
}
