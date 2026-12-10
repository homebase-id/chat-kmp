package id.homebase.chat.conversationlist

import co.touchlab.kermit.Logger
import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowErrorMessage
import id.homebase.chat.conversationlist.ConversationListUiEvent.ShowInfoMessage
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.ConversationMoments
import id.homebase.chat.moments.MomentMarkPlan
import id.homebase.chat.moments.MomentStream
import id.homebase.chat.moments.markMoment
import id.homebase.chat.moments.planMomentMark
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.ChatProtocol
import id.homebase.resources.MR
import id.homebase.resources.chat_error_moment_mark
import id.homebase.resources.chat_error_moment_remove
import id.homebase.resources.chat_moment_already
import id.homebase.resources.chat_moment_marked
import id.homebase.resources.chat_moment_removed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
) {
    private var refreshJob: Job? = null
    private var windowConversation: Uuid? = null
    private var windowMoments: List<Triple<Uuid, Boolean, Boolean>>? = null

    /** Rereads the conversation's moments when it opens or a moment in its loaded window changes. */
    fun onWindow(conversationId: Uuid, window: List<MessageUiModel>, momentsInChat: Boolean) {
        val shown = conversationId.takeIf { momentsInChat }
        val moments = window
            .filter { it.dataType == ChatProtocol.ChatMomentMessageDataType }
            .map { Triple(it.id, it.isDeleted, it.isPendingSend) }
        if (shown == windowConversation && moments == windowMoments) return
        if (shown != windowConversation) {
            refreshJob?.cancel()
            messagesUiState.update { it.copy(moments = ConversationMoments()) }
        }
        windowConversation = shown
        windowMoments = moments
        if (shown != null) refresh(shown)
    }

    private fun refresh(conversationId: Uuid) {
        if (conversationId != windowConversation) return
        refreshJob?.cancel()
        refreshJob = scope.launch {
            try {
                val moments = momentStream.conversationMoments(conversationId, self())
                if (conversationId == windowConversation) messagesUiState.update { it.copy(moments = moments) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "Couldn't read the moments of $conversationId" }
            }
        }
    }

    fun mark(target: MessageUiModel, payloadKeys: List<String>?) =
        runOnce(target.id, target.conversationId, MR.string.chat_error_moment_mark) {
            val moments = momentStream.conversationMoments(target.conversationId, self())
            when (val plan = planMomentMark(target, payloadKeys, moments.mediaKeys)) {
                MomentMarkPlan.AlreadyMoment -> sendEvent(ShowInfoMessage(MR.string.chat_moment_already))
                is MomentMarkPlan.Send -> {
                    chatMessageSenderService.markMoment(Uuid.random(), target, plan.payloadKeys)
                    sendEvent(ShowInfoMessage(MR.string.chat_moment_marked))
                }
            }
        }

    fun remove(messageId: Uuid, conversationId: Uuid, momentMessageIds: List<Uuid>) =
        runOnce(messageId, conversationId, MR.string.chat_error_moment_remove) {
            momentMessageIds.forEach { chatMessageActionService.deleteMessage(it, deleteForEveryone = true) }
            sendEvent(ShowInfoMessage(MR.string.chat_moment_removed))
        }

    private fun runOnce(
        messageId: Uuid,
        conversationId: Uuid,
        failure: StringResource,
        work: suspend () -> Unit,
    ) {
        var started = false
        messagesUiState.update { state ->
            started = messageId !in state.momentsBusy
            if (started) state.copy(momentsBusy = state.momentsBusy + messageId) else state
        }
        if (!started) return
        scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "Moment mark or remove failed for $messageId" }
                sendEvent(ShowErrorMessage(failure, e.message ?: ""))
            } finally {
                messagesUiState.update { it.copy(momentsBusy = it.momentsBusy - messageId) }
                refresh(conversationId)
            }
        }
    }
}
