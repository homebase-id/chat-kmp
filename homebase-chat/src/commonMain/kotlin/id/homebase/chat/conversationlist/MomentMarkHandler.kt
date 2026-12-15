package id.homebase.chat.conversationlist

import co.touchlab.kermit.Logger
import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowErrorMessage
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowInfoMessage
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.ConversationMoments
import id.homebase.chat.moments.MomentMarkPlan
import id.homebase.chat.moments.MomentMarkResult
import id.homebase.chat.moments.MomentPointer
import id.homebase.chat.moments.MomentStream
import id.homebase.chat.moments.MomentUnmarkResult
import id.homebase.chat.moments.hideMoments
import id.homebase.chat.moments.markMoment
import id.homebase.chat.moments.planMomentMark
import id.homebase.chat.moments.unmarkMoment
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.resources.MR
import id.homebase.resources.chat_error_moment_hide
import id.homebase.resources.chat_error_moment_hide_incomplete
import id.homebase.resources.chat_error_moment_mark
import id.homebase.resources.chat_error_moment_remove
import id.homebase.resources.chat_error_moment_remove_incomplete
import id.homebase.resources.chat_moment_already
import id.homebase.resources.chat_moment_hidden
import id.homebase.resources.chat_moment_marked
import id.homebase.resources.chat_moment_nothing_to_hide
import id.homebase.resources.chat_moment_nothing_to_remove
import id.homebase.resources.chat_moment_removed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import kotlin.uuid.Uuid

private const val TAG = "MomentMarkHandler"

internal class MomentMarkHandler(
    private val scope: CoroutineScope,
    private val messagesUiState: MutableStateFlow<MessageListUiState>,
    private val momentStream: MomentStream,
    private val chatMessageSenderService: ChatMessageSenderService,
    private val chatMessageActionService: ChatMessageActionService,
    private val self: suspend () -> OdinId?,
    private val sendEvent: (ConversationListUiEvent) -> Unit,
    private val confirmations: MomentSendConfirmations,
) {
    fun mark(target: MessageUiModel, payloadKeys: List<String>?) =
        runOnce(target.id, MR.string.chat_error_moment_mark) {
            when (val plan = planMomentMark(target, payloadKeys, messagesUiState.value.moments?.mediaKeys)) {
                MomentMarkPlan.NotLoaded -> Logger.w(tag = TAG) { "Mark of ${target.id} before the moments were read" }
                MomentMarkPlan.AlreadyMoment -> sendEvent(ShowInfoMessage(MR.string.chat_moment_already))
                is MomentMarkPlan.Send -> {
                    val confirmation = confirmations.action(MR.string.chat_moment_marked)
                    try {
                        send(target, plan.payloadKeys, description = null, onSending = confirmation::expect)
                        confirmation.arm()
                    } catch (e: Throwable) {
                        confirmation.cancel()
                        throw e
                    }
                }
            }
        }

    /**
     * A moment share's mark, planned against the moments held now, or [captured] by the share when the chat has
     * switched since; a message being marked or removed is Busy.
     */
    suspend fun markForShare(
        pointer: MomentPointer,
        description: String?,
        captured: ConversationMoments?,
        onSending: suspend (messageId: Uuid) -> Unit,
    ): MomentMarkResult {
        if (!claim(pointer.target.id)) return MomentMarkResult.Busy
        try {
            val moments = messagesUiState.value.moments?.takeIf { it.conversationId == pointer.target.conversationId } ?: captured
            return when (val plan = planMomentMark(pointer.target, pointer.payloadKeys, moments?.mediaKeys)) {
                MomentMarkPlan.NotLoaded -> MomentMarkResult.NotLoaded
                MomentMarkPlan.AlreadyMoment -> MomentMarkResult.AlreadyMoment
                is MomentMarkPlan.Send -> {
                    send(pointer.target, plan.payloadKeys, description, onSending)
                    MomentMarkResult.Sent
                }
            }
        } finally {
            release(pointer.target.id)
        }
    }

    private suspend fun send(
        target: MessageUiModel,
        payloadKeys: List<String>?,
        description: String?,
        onSending: suspend (messageId: Uuid) -> Unit,
    ) {
        val messageId = Uuid.random()
        onSending(messageId)
        chatMessageSenderService.markMoment(messageId, target, payloadKeys, description = description)
        messagesUiState.update { state ->
            val moments = state.moments?.takeIf { it.conversationId == target.conversationId }
            state.copy(moments = moments?.withMark(target, payloadKeys) ?: state.moments)
        }
    }

    fun unmark(target: MessageUiModel, payloadKeys: List<String>?) =
        runOnce(target.id, MR.string.chat_error_moment_remove) {
            sendEvent(
                when (chatMessageSenderService.unmarkMoment(target, payloadKeys, momentStream, chatMessageActionService, self())) {
                    MomentUnmarkResult.Removed -> ShowInfoMessage(MR.string.chat_moment_removed)
                    MomentUnmarkResult.NothingToRemove -> ShowInfoMessage(MR.string.chat_moment_nothing_to_remove)
                    MomentUnmarkResult.Incomplete -> ShowErrorMessage(MR.string.chat_error_moment_remove_incomplete)
                }
            )
        }

    fun hide(target: MessageUiModel, payloadKeys: List<String>?) =
        runOnce(target.id, MR.string.chat_error_moment_hide) {
            sendEvent(
                when (hideMoments(target, payloadKeys, momentStream, chatMessageActionService, self())) {
                    MomentUnmarkResult.Removed -> ShowInfoMessage(MR.string.chat_moment_hidden)
                    MomentUnmarkResult.NothingToRemove -> ShowInfoMessage(MR.string.chat_moment_nothing_to_hide)
                    MomentUnmarkResult.Incomplete -> ShowErrorMessage(MR.string.chat_error_moment_hide_incomplete)
                }
            )
        }

    private fun claim(messageId: Uuid): Boolean {
        var started = false
        messagesUiState.update { state ->
            started = messageId !in state.momentsBusy
            if (started) state.copy(momentsBusy = state.momentsBusy + messageId) else state
        }
        return started
    }

    private fun release(messageId: Uuid) = messagesUiState.update { it.copy(momentsBusy = it.momentsBusy - messageId) }

    private fun runOnce(messageId: Uuid, failure: StringResource, work: suspend () -> Unit) {
        if (!claim(messageId)) return
        scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "Moment mark or remove failed for $messageId" }
                sendEvent(ShowErrorMessage(failure, e.message ?: ""))
            } finally {
                release(messageId)
            }
        }
    }
}
