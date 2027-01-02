package id.homebase.chat.services.convo

import id.homebase.api.common.OdinId
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.MessageUiModel
import kotlin.time.Instant

/**
 * Somebody else sent [message], and it reached our server after [since], when the conversation was archived (by the
 * device's clock) or deleted. A reaction or an edit arrives as the message it changed, so an older one is never news.
 * [since] is null for one archived before apps kept the time: only a message heard live is known to be new then.
 * A deleted group stays away: we left it before, and whoever still writes there doesn't know yet.
 */
internal fun bringsBack(
    state: ConversationState,
    since: Instant?,
    message: MessageUiModel,
    me: OdinId?,
    isHeardLive: Boolean,
): Boolean {
    if (me == null || message.sender == null || message.sender == me || message.isDeleted || message.leavesConversationRow) return false
    val canComeBack = state == ConversationState.Archived || state == ConversationState.Deleted && message.isOneToOne(me)
    return canComeBack && if (since != null) message.created > since else isHeardLive
}
