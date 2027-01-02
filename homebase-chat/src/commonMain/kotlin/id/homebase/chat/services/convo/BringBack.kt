package id.homebase.chat.services.convo

import id.homebase.api.common.OdinId
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.MessageUiModel
import kotlin.time.Instant

/**
 * [since] is null for one archived before apps kept the time: only a message heard live is known to be new then.
 * A deleted group stays away: we left it before, and whoever still writes there doesn't know yet.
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
        me != null && !message.isDeleted && message.isOneToOne(me) && since != null && message.created > since
    else -> false
}
