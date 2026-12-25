package id.homebase.chat.moments

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.FailureKind
import id.homebase.api.client.serverReason
import id.homebase.api.file.SourceUnavailableException
import id.homebase.api.video.VideoCompressionService
import id.homebase.chat.conversationlist.RecipientGroupModel
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.builder.isPhotoOrVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.onFailure
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MomentShareUiState(
    /** One per [MomentShareViewModel.open]: the next share gets a sheet of its own. */
    val id: Int = 0,
    /** Null while they're read. */
    val recipients: List<RecipientGroupModel>? = null,
    /** No session to list chats for: the sheet asks for a sign-in. */
    val signedOut: Boolean = false,
    val chosen: RecipientModel? = null,
    val sending: Boolean = false,
    /** Share was tapped at least once, so only the person closes the sheet without the moment sent. */
    val attempted: Boolean = false,
    val initialDescription: String = "",
    /** Why the last Share failed, shown in the sheet: the app's snackbar is behind it. */
    val failure: MomentShareEvent? = null,
)

sealed interface MomentShareEvent {
    data class Shared(val recipient: RecipientModel) : MomentShareEvent
    data class NotPhotoOrVideo(val count: Int) : MomentShareEvent
    data class TooMany(val maxPhotos: Int) : MomentShareEvent
    data object SourceGone : MomentShareEvent
    data object VideoNotConverted : MomentShareEvent
    data class Failed(val kind: FailureKind, val reason: String?) : MomentShareEvent
}

/**
 * What an app shares as a moment: each pick's type, known before anything is read, and the files, read on Share.
 * [afterAttempt] gets what [read] returned once a send has ended, sent or failed; [onClosed] runs when no more will follow.
 */
class MomentPicks(
    val contentTypes: List<String>,
    val description: String = "",
    val afterAttempt: (List<AttachmentInput>) -> Unit = {},
    val onClosed: () -> Unit = {},
    val read: suspend () -> List<AttachmentInput>,
)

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
    /** Null when there is no session to list them for. */
    private val recipients: Flow<List<RecipientGroupModel>?>,
    private val send: suspend (RecipientModel, description: String, List<AttachmentInput>) -> Unit,
    /** The app's: a send the person started finishes even if they leave. */
    private val scope: CoroutineScope,
) : ViewModel() {
    private val _uiState = MutableStateFlow<MomentShareUiState?>(null)
    val uiState: StateFlow<MomentShareUiState?> = _uiState.asStateFlow()

    private val _events = Channel<MomentShareEvent>(Channel.BUFFERED, onUndeliveredElement = OutlivedMomentShares::offer)
    val events: Flow<MomentShareEvent> = _events.receiveAsFlow()

    private var picks: MomentPicks? = null
    private var listing: Job? = null
    private var opened = 0

    fun open(picks: MomentPicks) {
        if (_uiState.value != null) return
        refusal(picks.contentTypes)?.let {
            picks.onClosed()
            deliver(it)
            return
        }
        this.picks = picks
        _uiState.value = MomentShareUiState(id = ++opened, initialDescription = picks.description.toDescription().orEmpty())
        listing = viewModelScope.launch {
            recipients.collect { groups -> _uiState.update { it?.copy(recipients = groups.orEmpty(), signedOut = groups == null) } }
        }
    }

    /** Opens what [next] gives in place of a sheet never sent from; after an attempt it waits until that sheet is closed. */
    suspend fun openInstead(next: () -> MomentPicks?) {
        _uiState.first { it?.attempted != true }
        val picks = next() ?: return
        dismiss()
        open(picks)
    }

    fun choose(recipient: RecipientModel?) =
        _uiState.update { if (it == null || it.sending) it else it.copy(chosen = recipient, failure = null) }

    fun dismiss() {
        if (_uiState.value?.sending == true) return
        close()
    }

    private fun close() {
        listing?.cancel()
        listing = null
        picks?.onClosed?.invoke()
        picks = null
        _uiState.value = null
    }

    fun share(description: String) {
        val state = _uiState.value ?: return
        val recipient = state.chosen ?: return
        val picks = picks ?: return
        if (state.sending) return
        _uiState.value = state.copy(sending = true, attempted = true, failure = null)
        scope.launch {
            val outcome = try {
                val files = picks.read()
                try {
                    send(recipient, description, files)
                } finally {
                    picks.afterAttempt(files)
                }
                close()
                MomentShareEvent.Shared(recipient)
            } catch (e: CancellationException) {
                if (!currentCoroutineContext().isActive) throw e
                Logger.w(tag = TAG, throwable = e) { "moment not shared: cancelled under the send" }
                MomentShareEvent.Failed(FailureKind.Other, reason = null)
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "moment not shared" }
                failureOf(e)
            } finally {
                _uiState.update { it?.copy(sending = false) }
            }
            if (outcome !is MomentShareEvent.Shared) _uiState.update { it?.copy(failure = outcome) }
            if (!viewModelScope.isActive) close()
            deliver(outcome)
        }
    }

    // A cleared channel hands what it held to onUndeliveredElement; trySend on it doesn't, so this does.
    private fun deliver(event: MomentShareEvent) {
        _events.trySend(event).onFailure { OutlivedMomentShares.offer(event) }
    }

    override fun onCleared() {
        _events.cancel()
        dismiss()
    }

    companion object {
        /** Whether [open] takes a share of these types. */
        fun canHold(contentTypes: List<String>): Boolean = refusal(contentTypes) == null

        private const val TAG = "MomentShareViewModel"

        // A segmented video's playlist rides as a payload of its own.
        private fun payloadsOf(contentType: String) = if (VideoCompressionService.canRead(contentType)) 2 else 1

        private fun failureOf(e: Exception): MomentShareEvent = when (e) {
            is MomentSourceGone, is SourceUnavailableException -> MomentShareEvent.SourceGone
            is MomentVideoNotConverted -> MomentShareEvent.VideoNotConverted
            else -> MomentShareEvent.Failed(FailureKind.of(e), e.serverReason())
        }

        /** Why [open] would turn a share of these types away, or null. */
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
