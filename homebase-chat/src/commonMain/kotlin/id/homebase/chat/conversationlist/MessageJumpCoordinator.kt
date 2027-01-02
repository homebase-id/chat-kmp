package id.homebase.chat.conversationlist

import co.touchlab.kermit.Logger
import id.homebase.chat.services.AroundMessage
import id.homebase.core.util.ScrollPosition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
 * Single decision point for "take me to this message": pinned bar, reply quote, search result, notification and opening a
 * chat at a message all route through here. One jump runs at a time, so one [cancel] stops any of them.
 *
 * A re-centered window arrives reactively, so a jump that loads can't resolve a scroll index in the same tick (the rendered
 * list is still the old window). It arms [pendingTarget] and the message collector in
 * `ConversationListViewModel.loadMessagesForConversation` resolves it when the new window emits.
 *
 * Only for the main thread, [scope] included: a jump that is cancelled can't come back between two of its steps.
 *
 * @param showFromHere Shows the chat around a message, or returns false and leaves it as it is.
 * @param fetch The same with what is missing from our server.
 * @param awaitArrival Waits for a sync to bring a message; true at once when it is here, false when it didn't come in time.
 */
internal class MessageJumpCoordinator(
    private val scope: CoroutineScope,
    private val messagesUiState: MutableStateFlow<MessageListUiState>,
    private val isMessageInWindow: (conversationId: Uuid, messageId: Uuid) -> Boolean,
    private val isMessageShown: suspend (conversationId: Uuid, messageId: Uuid) -> Boolean,
    private val isExcludedFromView: (conversationId: Uuid, messageId: Uuid) -> Boolean,
    private val showFromHere: suspend (conversationId: Uuid, messageId: Uuid) -> Boolean,
    private val fetch: suspend (conversationId: Uuid, messageId: Uuid) -> AroundMessage,
    private val awaitArrival: suspend (conversationId: Uuid, messageId: Uuid) -> Boolean,
    private val reportNotShown: (conversationId: Uuid, messageId: Uuid, outcome: AroundMessage) -> Unit,
    private val reportExcluded: (conversationId: Uuid, messageId: Uuid) -> Unit,
    private val reportFailed: suspend (conversationId: Uuid, messageId: Uuid, cause: Exception) -> Unit,
) {
    private data class Target(val conversationId: Uuid, val messageId: Uuid)

    private var armed: Target? = null

    val pendingTarget: Uuid? get() = armed?.messageId

    private var running: Job? = null

    /** Whatever jump there is: nothing moves the list any more, and nothing is reported. What it fetched stays. */
    fun cancel() {
        running?.cancel()
        giveUp()
    }

    private fun giveUp() {
        val target = pendingTarget
        armed = null
        messagesUiState.update {
            it.copy(awaitingJumpMessageId = null, highlightedMessageId = it.highlightedMessageId.takeUnless { id -> id == target })
        }
    }

    /**
     * Matches the armed target against a freshly emitted window, disarming once
     * it lands or once it turns out this view will never render it.
     */
    fun resolvePendingJump(messages: List<MessageListContentModel>, isBeforeStart: (messageId: Uuid) -> Boolean = { false }): JumpTargetResolution {
        val (conversationId, messageId) = armed ?: return JumpTargetResolution.Pending
        val index = messages.indexOfLast { it.shows(messageId) }
        if (index >= 0) {
            isOver()
            return JumpTargetResolution.Landed(index)
        }
        if (!isExcludedFromView(conversationId, messageId) && !isBeforeStart(messageId)) return JumpTargetResolution.Pending
        isOver()
        reportExcluded(conversationId, messageId)
        return JumpTargetResolution.ExcludedFromView
    }

    // Another load can bring the target before the jump's own: that one then ends without a word.
    private fun isOver() {
        armed = null
        messagesUiState.update { it.copy(awaitingJumpMessageId = null) }
    }

    /** In the chat that is open. Does nothing while a jump to [messageId] is still running. */
    fun jumpTo(conversationId: Uuid, messageId: Uuid) {
        if (running?.isActive == true && armed == Target(conversationId, messageId)) return
        cancel()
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

        start(conversationId, messageId) {
            if (hasInWindow(conversationId, messageId)) AroundMessage.Shown else fetchAndShow(conversationId, messageId, isAnnounced = false)
        }
    }

    /**
     * Opens a chat at [messageId] when this device can show that. When not it opens with what is here, through [loadWhatIsHere],
     * and the jump goes on beside it. For one a notification [isAnnounced] it waits first, as a sync is to bring that, and
     * asks our server only when none did.
     */
    suspend fun openAt(conversationId: Uuid, messageId: Uuid, isAnnounced: Boolean, loadWhatIsHere: suspend () -> Unit) {
        cancel()
        val target = Target(conversationId, messageId)
        armed = target
        if (hasInWindow(conversationId, messageId)) return
        loadWhatIsHere()
        if (armed != target) return
        start(conversationId, messageId) { fetchAndShow(conversationId, messageId, isAnnounced) }
    }

    private suspend fun hasInWindow(conversationId: Uuid, messageId: Uuid) =
        isMessageShown(conversationId, messageId) || showFromHere(conversationId, messageId)

    private fun start(conversationId: Uuid, messageId: Uuid, load: suspend () -> AroundMessage) {
        val target = Target(conversationId, messageId)
        armed = target
        messagesUiState.update { it.copy(highlightedMessageId = messageId) }
        running = scope.launch {
            val outcome = try {
                load()
            } catch (e: Exception) {
                ensureActive()
                if (armed != target) return@launch
                giveUp()
                reportFailed(conversationId, messageId, e)
                return@launch
            }
            ensureActive()
            if (armed != target) return@launch
            if (outcome == AroundMessage.Shown) {
                // Still armed: the window it loaded isn't drawn yet.
                messagesUiState.update { it.copy(awaitingJumpMessageId = null) }
            } else {
                giveUp()
                reportNotShown(conversationId, messageId, outcome)
            }
        }
    }

    /** For a notification's message no sync brought. Without it the answer stays that it hasn't arrived: it is most likely new. */
    private suspend fun fetchesOlder(conversationId: Uuid, messageId: Uuid): Boolean = try {
        fetch(conversationId, messageId) == AroundMessage.Shown
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        Logger.w(throwable = e, tag = JumpTargetWaiter.TAG) { "looking up $messageId in $conversationId failed" }
        false
    }

    private suspend fun fetchAndShow(conversationId: Uuid, messageId: Uuid, isAnnounced: Boolean): AroundMessage {
        messagesUiState.update { it.copy(awaitingJumpMessageId = messageId) }
        if (!isAnnounced) {
            val outcome = fetch(conversationId, messageId)
            if (outcome != AroundMessage.NotSynced) return outcome
        }
        if (!awaitArrival(conversationId, messageId)) {
            return if (isAnnounced && fetchesOlder(conversationId, messageId)) AroundMessage.Shown else AroundMessage.NotSynced
        }
        // It may have come into the window by itself, or be left out of it for what is missing after it.
        return if (hasInWindow(conversationId, messageId)) AroundMessage.Shown else fetch(conversationId, messageId)
    }
}

/** A moment has no bubble: its status line is where it shows. */
internal fun MessageListContentModel.shows(messageId: Uuid): Boolean = when (this) {
    is MessageListContentModel.Message -> message.id == messageId
    is MessageListContentModel.Moment -> messageId in messageIds
    else -> false
}
