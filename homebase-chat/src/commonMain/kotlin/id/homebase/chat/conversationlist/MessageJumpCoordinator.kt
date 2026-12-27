package id.homebase.chat.conversationlist

import id.homebase.chat.services.AroundMessage
import id.homebase.core.util.ScrollPosition
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlin.uuid.Uuid

/** Outcome of matching an armed jump target against a freshly emitted window. */
internal sealed interface JumpTargetResolution {
    /** Rendered at [index]; the coordinator has disarmed. */
    data class Landed(val index: Int) : JumpTargetResolution

    /** Nothing armed, or not rendered yet — stays armed so a later emission retries. */
    data object Pending : JumpTargetResolution

    /** In the window but filtered out of the rendered list, so it can never land. */
    data object ExcludedFromView : JumpTargetResolution
}

/**
 * Single decision point for "take me to this message" — pinned bar, reply quote,
 * search result and the conversation-open path all route through here.
 *
 * A re-centered window arrives reactively, so the load-around branch can't
 * resolve a scroll index in the same tick (the rendered list is still the old
 * window). It arms [pendingTarget] and the message collector in
 * `ConversationListViewModel.loadMessagesForConversation` resolves it when the
 * new window emits.
 */
internal class MessageJumpCoordinator(
    private val messagesUiState: MutableStateFlow<MessageListUiState>,
    private val isMessageInWindow: (conversationId: Uuid, messageId: Uuid) -> Boolean,
    private val isExcludedFromView: (conversationId: Uuid, messageId: Uuid) -> Boolean,
    private val loadAroundMessage: suspend (conversationId: Uuid, messageId: Uuid) -> AroundMessage,
    private val reportNotShown: (conversationId: Uuid, messageId: Uuid, outcome: AroundMessage) -> Unit,
    private val reportExcluded: (conversationId: Uuid, messageId: Uuid) -> Unit,
) {
    var pendingTarget: Uuid? = null
        private set

    private var pendingConversationId: Uuid? = null

    private class Jump(val messageId: Uuid, val job: Job)

    private var running: Jump? = null

    /** A jump still fetching its target from our server gives way: it would put its window in place of the newer one's. */
    fun arm(conversationId: Uuid, messageId: Uuid?) {
        running?.job?.cancel()
        running = null
        pendingTarget = messageId
        pendingConversationId = messageId?.let { conversationId }
    }

    fun disarm() {
        pendingTarget = null
        pendingConversationId = null
    }

    /**
     * Matches the armed target against a freshly emitted window, disarming once
     * it lands or once it turns out this view will never render it.
     */
    fun resolvePendingJump(messages: List<MessageListContentModel>): JumpTargetResolution {
        val target = pendingTarget ?: return JumpTargetResolution.Pending
        val conversationId = pendingConversationId ?: return JumpTargetResolution.Pending
        val index = messages.indexOfLast { it.shows(target) }
        if (index >= 0) {
            disarm()
            return JumpTargetResolution.Landed(index)
        }
        if (!isExcludedFromView(conversationId, target)) return JumpTargetResolution.Pending
        disarm()
        reportExcluded(conversationId, target)
        return JumpTargetResolution.ExcludedFromView
    }

    /**
     * Re-seeds a window centered on [messageId] unless one already holds it.
     * Reporting one that isn't shown is the caller's, because on a notification tap
     * [AroundMessage.NotHere] means "not synced yet" and is waited on rather than told.
     */
    suspend fun ensureWindowContains(conversationId: Uuid, messageId: Uuid): AroundMessage {
        if (isMessageInWindow(conversationId, messageId)) return AroundMessage.Shown
        return loadAroundMessage(conversationId, messageId)
    }

    /** Does nothing while a jump to [messageId] is still running. */
    suspend fun jumpToMessage(conversationId: Uuid, messageId: Uuid) {
        if (running?.messageId == messageId) return
        // Before the window checks: an excluded target IS in the window, so they
        // would read it as "not here yet" and arm a retry that can never resolve.
        if (isExcludedFromView(conversationId, messageId)) {
            reportExcluded(conversationId, messageId)
            return
        }

        val renderedIndex = if (isMessageInWindow(conversationId, messageId)) {
            messagesUiState.value.messages.indexOfLast { it.shows(messageId) }
        } else {
            -1
        }

        if (renderedIndex != -1) {
            if (running != null) arm(conversationId, null)
            messagesUiState.update {
                it.copy(
                    scrollPosition = ScrollPosition(
                        firstVisibleItemIndex = renderedIndex,
                        triggerScroll = true,
                        animate = true,
                    ),
                    highlightedMessageId = messageId,
                )
            }
            return
        }

        arm(conversationId, messageId)
        messagesUiState.update { it.copy(highlightedMessageId = messageId) }
        val jump = Jump(messageId, currentCoroutineContext().job).also { running = it }
        val outcome = try {
            ensureWindowContains(conversationId, messageId)
        } finally {
            if (running === jump) running = null
        }
        if (outcome != AroundMessage.Shown) {
            reportNotShown(conversationId, messageId, outcome)
            if (pendingTarget == messageId) disarm()
            messagesUiState.update {
                if (it.highlightedMessageId == messageId) it.copy(highlightedMessageId = null)
                else it
            }
        }
    }
}

/** A moment has no bubble: its status line is where it shows. */
internal fun MessageListContentModel.shows(messageId: Uuid): Boolean = when (this) {
    is MessageListContentModel.Message -> message.id == messageId
    is MessageListContentModel.Moment -> messageId in messageIds
    else -> false
}
