package id.homebase.chat.moments

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.FailureKind
import id.homebase.api.client.serverReason
import id.homebase.api.video.VideoCompressionService
import id.homebase.chat.conversationlist.RecipientGroupModel
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.builder.isPhotoOrVideo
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
    /** No session to list chats for: the sheet asks for a sign-in. */
    val signedOut: Boolean = false,
    val chosen: RecipientModel? = null,
    val sending: Boolean = false,
)

sealed interface MomentShareEvent {
    data class Shared(val recipient: RecipientModel) : MomentShareEvent
    data class NotPhotoOrVideo(val count: Int) : MomentShareEvent
    data class TooMany(val maxPhotos: Int) : MomentShareEvent
    data object SourceGone : MomentShareEvent
    data object VideoNotConverted : MomentShareEvent
    data class Failed(val kind: FailureKind, val reason: String?) : MomentShareEvent
}

/** What an app shares as a moment: each pick's type, known before anything is read, and the files, read on Share. */
class MomentPicks(val contentTypes: List<String>, val read: suspend () -> List<AttachmentInput>)

/** Outcomes a closed sheet never showed, for the app's own snackbar. */
object OutlivedMomentShares {
    private val queue = Channel<MomentShareEvent>(Channel.BUFFERED)
    val outcomes: Flow<MomentShareEvent> = queue.receiveAsFlow()

    fun offer(event: MomentShareEvent) {
        queue.trySend(event)
    }
}

/** Share as moment, opened by another app with what to send: a chat, an optional description, then the send. */
class MomentShareViewModel(
    val enabled: StateFlow<Boolean>,
    /** Null when there is no session to list them for. */
    private val recipients: suspend () -> List<RecipientGroupModel>?,
    private val send: suspend (RecipientModel, description: String, List<AttachmentInput>) -> Unit,
    /** The app's: a send the person started finishes even if they leave. */
    private val scope: CoroutineScope,
) : ViewModel() {
    private val _uiState = MutableStateFlow<MomentShareUiState?>(null)
    val uiState: StateFlow<MomentShareUiState?> = _uiState.asStateFlow()

    private val _events = Channel<MomentShareEvent>(Channel.BUFFERED, onUndeliveredElement = OutlivedMomentShares::offer)
    val events: Flow<MomentShareEvent> = _events.receiveAsFlow()

    private var picks: MomentPicks? = null

    fun open(picks: MomentPicks) {
        if (!enabled.value || _uiState.value != null) return
        refusal(picks.contentTypes)?.let { _events.trySend(it); return }
        this.picks = picks
        _uiState.value = MomentShareUiState()
        viewModelScope.launch {
            val groups = recipients()
            _uiState.update { it?.copy(recipients = groups.orEmpty(), signedOut = groups == null) }
        }
    }

    fun choose(recipient: RecipientModel?) = _uiState.update { if (it == null || it.sending) it else it.copy(chosen = recipient) }

    fun dismiss() = _uiState.update { if (it?.sending == true) it else null }

    fun share(description: String) {
        val state = _uiState.value ?: return
        val recipient = state.chosen ?: return
        val read = picks?.read ?: return
        if (state.sending) return
        _uiState.value = state.copy(sending = true)
        scope.launch {
            val outcome = try {
                send(recipient, description, read())
                _uiState.value = null
                MomentShareEvent.Shared(recipient)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "moment not shared" }
                _uiState.update { it?.copy(sending = false) }
                when (e) {
                    is MomentSourceGone -> MomentShareEvent.SourceGone
                    is MomentVideoNotConverted -> MomentShareEvent.VideoNotConverted
                    else -> MomentShareEvent.Failed(FailureKind.of(e), e.serverReason() ?: e.message)
                }
            }
            // Cleared, the channel hands it to OutlivedMomentShares.
            _events.send(outcome)
        }
    }

    override fun onCleared() {
        _events.cancel()
    }

    private companion object {
        const val TAG = "MomentShareViewModel"

        // A segmented video's playlist rides as a payload of its own.
        fun payloadsOf(contentType: String) = if (VideoCompressionService.canRead(contentType)) 2 else 1

        fun refusal(contentTypes: List<String>): MomentShareEvent? {
            val notMedia = contentTypes.count { !isPhotoOrVideo(it) }
            return when {
                notMedia > 0 -> MomentShareEvent.NotPhotoOrVideo(notMedia)
                contentTypes.size > MomentDescriptor.MAX_ITEMS || contentTypes.sumOf(::payloadsOf) > HomebaseProtocol.MaxPayloadsPerFile ->
                    MomentShareEvent.TooMany(minOf(MomentDescriptor.MAX_ITEMS, HomebaseProtocol.MaxPayloadsPerFile))
                else -> null
            }
        }
    }
}
