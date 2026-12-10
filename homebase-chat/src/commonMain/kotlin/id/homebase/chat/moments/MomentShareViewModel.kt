package id.homebase.chat.moments

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.FailureKind
import id.homebase.api.client.serverReason
import id.homebase.chat.conversationlist.RecipientGroupModel
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.services.builder.AttachmentInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MomentShareUiState(
    /** Null while they're read. */
    val recipients: List<RecipientGroupModel>? = null,
    val chosen: RecipientModel? = null,
    val sending: Boolean = false,
)

sealed interface MomentShareEvent {
    data class Shared(val recipient: RecipientModel) : MomentShareEvent
    data object SourceGone : MomentShareEvent
    data class Failed(val kind: FailureKind, val reason: String?) : MomentShareEvent
}

/** Share as moment, opened by another app with what to send: a chat, an optional description, then the send. */
class MomentShareViewModel(
    val enabled: StateFlow<Boolean>,
    private val recipients: suspend () -> List<RecipientGroupModel>,
    private val send: suspend (RecipientModel, description: String, List<AttachmentInput>) -> Unit,
    /** The app's: a send the person started finishes even if they leave. */
    private val scope: CoroutineScope,
) : ViewModel() {
    private val _uiState = MutableStateFlow<MomentShareUiState?>(null)
    val uiState: StateFlow<MomentShareUiState?> = _uiState.asStateFlow()

    private val _events = Channel<MomentShareEvent>(Channel.BUFFERED)
    val events: Flow<MomentShareEvent> = _events.receiveAsFlow()

    private var attachments: (suspend () -> List<AttachmentInput>)? = null

    /** [attachments] is read once a chat is chosen and Share tapped; it hands its files to the send. */
    fun open(attachments: suspend () -> List<AttachmentInput>) {
        if (!enabled.value || _uiState.value != null) return
        this.attachments = attachments
        _uiState.value = MomentShareUiState()
        viewModelScope.launch {
            val groups = recipients()
            _uiState.update { it?.copy(recipients = groups) }
        }
    }

    fun choose(recipient: RecipientModel?) = _uiState.update { if (it == null || it.sending) it else it.copy(chosen = recipient) }

    fun dismiss() = _uiState.update { if (it?.sending == true) it else null }

    fun share(description: String) {
        val state = _uiState.value ?: return
        val recipient = state.chosen ?: return
        val read = attachments ?: return
        if (state.sending) return
        _uiState.value = state.copy(sending = true)
        scope.launch {
            try {
                send(recipient, description, read())
                _uiState.value = null
                _events.send(MomentShareEvent.Shared(recipient))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "moment not shared" }
                _uiState.update { it?.copy(sending = false) }
                _events.send(if (e is MomentSourceGone) MomentShareEvent.SourceGone else MomentShareEvent.Failed(FailureKind.of(e), e.serverReason() ?: e.message))
            }
        }
    }

    private companion object {
        const val TAG = "MomentShareViewModel"
    }
}
