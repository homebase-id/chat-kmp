package id.homebase.chat.services.convo

import id.homebase.api.common.OdinId
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.MessageUiModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlin.time.Instant
import kotlin.uuid.Uuid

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
        me != null && !message.isFromActiveUser(me) && !message.isDeleted && message.isOneToOne(me) && since != null && message.created > since
    else -> false
}

/** Keyed on the time, not the id alone: archived or deleted again, a chat may come back again. */
internal class BringBackGate {
    private val fired = MutableStateFlow(emptyMap<Uuid, Instant>())

    fun markFired(conversationId: Uuid, since: Instant?): Boolean =
        since == null || fired.getAndUpdate { it + (conversationId to since) }[conversationId] != since

    fun unmark(conversationId: Uuid) = fired.update { it - conversationId }

    fun clear() {
        fired.value = emptyMap()
    }
}
