package id.homebase.core.ui.screens.moments

import id.homebase.chat.widget.opened
import id.homebase.core.util.failureText
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.video.isHlsVideo
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import kotlinx.coroutines.CancellationException
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.files.ExportDestination
import id.homebase.api.client.drives.files.PayloadDownloadService
import id.homebase.api.common.OdinId
import id.homebase.api.coroutines.ioDispatcher
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.extensionForContentType
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.core.contacts.ContactUiModel
import id.homebase.core.contacts.ContactService
import id.homebase.core.moments.services.MomentCommentItem
import id.homebase.core.moments.services.MomentFeedItem
import id.homebase.core.moments.services.MomentsSource
import id.homebase.core.settings.UserPreferences
import id.homebase.core.util.AlbumSaveResult
import id.homebase.core.util.AlbumSaver
import id.homebase.core.util.saveReceived
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "MomentDetailViewModel"

/**
 * Resolves a single moment by id from the live feed flow. We deliberately
 * source from [MomentsSource.feed] rather than re-querying the DB:
 *  - The user lands here from the feed, where the moment is already in
 *    memory — no extra read needed for the happy path.
 *  - When new sync batches arrive (e.g. a description edit replays from
 *    another device), the source re-emits and the detail screen
 *    re-renders automatically.
 *  - On cold start before the feed has loaded, `moment` stays null and the
 *    screen shows a loading state until the feed populates.
 *
 * Comments stream from [MomentsSource.commentsFor] for the same
 * `momentId` — the service handles cold-load + live event-bus updates so the
 * VM just merges the snapshot into uiState.
 */
class MomentDetailViewModel(
    private val momentId: Uuid,
    private val initialPayloadKey: String?,
    private val momentsSource: MomentsSource,
    private val credentialsManager: CredentialsManager,
    private val userPreferences: UserPreferences,
    private val contactService: ContactService,
    private val payloadReader: PayloadReader,
    private val fileOperationsProvider: FileOperationsProvider,
    private val payloadDownloadService: PayloadDownloadService,
    private val albumSaver: AlbumSaver,
) : ViewModel() {

    private val _overlay = MutableStateFlow<FullScreenOverlay?>(null)
    private val _selfOdinId = MutableStateFlow<OdinId?>(null)

    /**
     * Compose-screen-local state, bundled into a single flow so the
     * [uiState] combine stays within the 5-flow typed overload.
     */
    private data class ScreenLocalState(
        val isEditingDescription: Boolean = false,
        val descriptionDraft: String = "",
        val isSavingDescription: Boolean = false,
        val isDeletingMoment: Boolean = false,
        val isSavingMedia: Boolean = false,
        val isSharingMedia: Boolean = false,
        val showReactionsSheet: Boolean = false,
        val isReactionsLoading: Boolean = false,
        val reactions: List<MomentReactionUiModel> = emptyList(),
    )

    private val _screenLocal = MutableStateFlow(ScreenLocalState())

    private val _events = MutableSharedFlow<MomentDetailUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<MomentDetailUiEvent> = _events.asSharedFlow()

    /**
     * Snapshot at construction time — `UserPreferences.preferredUserReactions`
     * is a plain `var`, not a flow. Chat reads it the same way. If/when the
     * preference becomes reactive we can promote this into the combine.
     */
    private val userDefaultReactions: List<String> =
        userPreferences.preferredUserReactions.takeIf { it.isNotEmpty() }
            ?: listOf("❤️", "😂", "😮", "😢", "🔥", "👏")

    init {
        // Self-identity for "is this comment mine" checks. Owner-side files
        // also tend to have a null senderOdinId, so the UI's "mine" predicate
        // accepts either null or a match on this id.
        viewModelScope.launch {
            _selfOdinId.value = credentialsManager.getActiveCredentials()?.domain
        }
    }

    private val momentInChat: Flow<Pair<MomentFeedItem, SharedInChat>?> =
        combine(momentsSource.feed, contactService.contacts) { feed, contacts ->
            momentIn(feed)?.let { it to it.sharedInChat(contacts) }
        }

    val uiState: StateFlow<MomentDetailUiState> = combine(
        momentInChat,
        _overlay,
        momentsSource.commentsFor(momentId),
        _screenLocal,
        _selfOdinId,
    ) { shown, overlay, comments, local, self ->
        stateOf(shown?.first, self, comments).copy(
            fullScreenOverlay = overlay,
            isEditingDescription = local.isEditingDescription,
            descriptionDraft = local.descriptionDraft,
            isSavingDescription = local.isSavingDescription,
            isDeleting = local.isDeletingMoment,
            isSavingMedia = local.isSavingMedia,
            isSharingMedia = local.isSharingMedia,
            sharedInChat = shown?.second,
            showReactionsSheet = local.showReactionsSheet,
            isReactionsLoading = local.isReactionsLoading,
            reactions = local.reactions,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        // The moment the feed already holds, so the screen's first frame shows its media rather than a spinner.
        stateOf(
            momentIn(momentsSource.feed.value),
            _selfOdinId.value,
            momentsSource.commentsFor(momentId).value,
        ),
    )

    private fun momentIn(feed: List<MomentFeedItem>): MomentFeedItem? = feed.firstOrNull { it.id == momentId }

    private fun stateOf(
        moment: MomentFeedItem?,
        self: OdinId?,
        comments: List<MomentCommentItem>,
    ) = MomentDetailUiState(
        moment = moment,
        removal = moment?.let(momentsSource::removal),
        isLoading = moment == null,
        initialPayloadKey = initialPayloadKey,
        comments = comments,
        selfOdinId = self,
        userDefaultReactions = userDefaultReactions,
        // Owner-side moment files have a null senderOdinId (the server only
        // populates it on the receiving drive); a match on self catches a file sent to self.
        isMine = moment != null && (moment.senderOdinId == null || (self != null && moment.senderOdinId == self)),
    )

    /**
     * Diagnostic: log every comment-list change observed on this VM's
     * uiState. If the line fires but the row doesn't appear on screen, the
     * gap is in the composable's recomposition.
     *
     * Must live in a second init block placed AFTER [uiState] is declared.
     * With `Dispatchers.Main.immediate` (the default for `viewModelScope`),
     * `launch { ... }` can execute its body synchronously during init — if
     * this ran in the first init block, `uiState` would still be null at
     * that moment and the `.map { … }` operator would NPE.
     */
    init {
        viewModelScope.launch {
            uiState
                .map {
                    // Service emits newest-first, so [0] is the newest comment.
                    // distinctUntilChanged-on-pair fires only when either the
                    // count or the newest id changes, so an edit/reaction
                    // re-emit of the same head doesn't spam the log.
                    val newest = it.comments.firstOrNull()
                    Triple(it.comments.size, newest?.id, newest?.senderOdinId?.domainName)
                }
                .distinctUntilChanged()
                .collect { (size, newestId, newestSender) ->
                    Logger.d(tag = TAG) {
                        "uiState comments updated: moment=$momentId count=$size " +
                            "newest=$newestId sender=${newestSender ?: "self"}"
                    }
                }
        }
    }

    private fun MomentFeedItem.sharedInChat(contacts: List<ContactUiModel>) = SharedInChat(
        sharedBy = senderOdinId?.displayName(contacts),
        sentBy = inChat.sentBy?.displayName(contacts),
        isMarked = inChat.isMarked,
        sharedAtMs = createdMs,
    )

    /**
     * Friendly display name from the user's contacts when one is on file;
     * falls back to the raw domain. Mirrors the lookup pattern used in
     * `MessageInfoViewModel`. Blank contact names are skipped so a contact
     * saved with no name doesn't render as an empty pill.
     */
    private fun OdinId.displayName(contacts: List<ContactUiModel>): String {
        val contact = contacts.firstOrNull { it.odinId == this }
        return contact?.name?.takeIf { it.isNotBlank() } ?: domainName
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun onAction(action: MomentDetailUiAction) {
        when (action) {
            is MomentDetailUiAction.MediaClicked -> {
                val moment = uiState.value.moment ?: return
                val payload = moment.payloads.firstOrNull { it.key == action.payloadKey } ?: return

                // Audio, documents and other types do nothing yet.
                if (!payload.isVisualMedia()) return
                _overlay.value = FullScreenOverlay.ViewMessageData(
                    messageId = moment.id,
                    // No author name here for the viewer's top bar.
                    title = "",
                    userDate = Instant.fromEpochMilliseconds(moment.userDateMs),
                    content = moment.description,
                    fileId = moment.fileId,
                    driveId = moment.driveId,
                    payloads = moment.payloads.filter { it.isVisualMedia() },
                    keyHeader = moment.keyHeader,
                    selectedPayloadKey = action.payloadKey,
                ).opened()
            }

            MomentDetailUiAction.CloseFullScreenOverlay -> {
                _overlay.value = null
            }

            MomentDetailUiAction.StartEditDescription -> {
                // Owner-only; seed the draft with the current description.
                if (!uiState.value.isMine) return
                val current = uiState.value.moment?.description.orEmpty()
                _screenLocal.update {
                    it.copy(isEditingDescription = true, descriptionDraft = current)
                }
            }

            is MomentDetailUiAction.DescriptionDraftChanged ->
                _screenLocal.update { it.copy(descriptionDraft = action.text) }

            MomentDetailUiAction.SaveDescriptionEdit -> saveDescriptionEdit()

            MomentDetailUiAction.CancelDescriptionEdit ->
                _screenLocal.update { it.copy(isEditingDescription = false, descriptionDraft = "") }

            is MomentDetailUiAction.ToggleReactionOnMoment -> toggleMomentReaction(action.emoji)

            is MomentDetailUiAction.ToggleReactionOnComment ->
                toggleCommentReaction(action.commentId, action.emoji)

            MomentDetailUiAction.DeleteMoment -> deleteMoment()

            MomentDetailUiAction.ShowInChat -> momentsSource.showInChat(momentId)

            is MomentDetailUiAction.ShareMedia -> shareMedia(action.payloadKey)

            is MomentDetailUiAction.SaveMedia -> saveMedia(action.payloadKey)

            MomentDetailUiAction.OpenReactionsSheet -> openReactionsSheet()

            MomentDetailUiAction.DismissReactionsSheet ->
                _screenLocal.update { it.copy(showReactionsSheet = false) }
        }
    }

    fun markShown() {
        val moment = uiState.value.moment ?: return
        viewModelScope.launch {
            try {
                momentsSource.markShown(moment)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Logger.e(throwable = t, tag = TAG) { "markShown failed for moment=$momentId: ${t.message}" }
            }
        }
    }

    /**
     * Open the "who reacted" sheet and refresh the reactor list. The chip
     * preview on the detail screen reads `reactionPreview` (already live), so
     * the only thing this call adds is the per-user attribution — fresh on
     * every open so a reactor who joined while the sheet was closed still
     * appears.
     */
    private fun openReactionsSheet() {
        _screenLocal.update { it.copy(showReactionsSheet = true) }
        if (_screenLocal.value.isReactionsLoading) return
        loadReactions()
    }

    private fun loadReactions() {
        _screenLocal.update { it.copy(isReactionsLoading = true) }
        viewModelScope.launch {
            try {
                val raw = momentsSource.getReactionsForMoment(momentId)
                val resolved = raw.map { entry ->
                    val displayName = contactService.resolveByOdinId(entry.odinId).name
                        .takeIf { it.isNotBlank() }
                        ?: entry.odinId.domainName
                    MomentReactionUiModel(
                        odinId = entry.odinId,
                        displayName = displayName,
                        emoji = entry.emoji,
                    )
                }
                _screenLocal.update {
                    it.copy(reactions = resolved, isReactionsLoading = false)
                }
            } catch (t: Throwable) {
                Logger.e(throwable = t, tag = TAG) { "loadReactions failed: ${t.message}" }
                _screenLocal.update { it.copy(isReactionsLoading = false) }
            }
        }
    }

    /**
     * The selected payload as a file for the share sheet, with the moment's caption ([PayloadDownloadService.exportPlayable]:
     * an HLS video becomes an MP4). [isSharingMedia] gates the spinner over the export, the slow part.
     */
    @OptIn(ExperimentalEncodingApi::class)
    private fun shareMedia(payloadKey: String) {
        if (_screenLocal.value.isSharingMedia) return
        val moment = uiState.value.moment ?: return
        val payload = moment.payloads.firstOrNull { it.key == payloadKey } ?: return
        val ivString = payload.iv ?: run {
            Logger.e(tag = TAG) { "shareMedia: payload $payloadKey has no IV" }
            _events.tryEmit(MomentDetailUiEvent.ShareFailed("Payload missing key header"))
            return
        }
        val keyHeader = KeyHeader(ivString.bytes, moment.keyHeader.aesKey)
        val caption = moment.description.takeIf { it.isNotBlank() }

        _screenLocal.update { it.copy(isSharingMedia = true) }
        viewModelScope.launch {
            try {
                val sharePath = withContext(ioDispatcher) {
                    payloadDownloadService.exportPlayable(
                        moment.driveId, moment.fileId, payload, keyHeader,
                        ExportDestination.ShareOutbound(".${extensionForContentType(payload.contentType)}"),
                    )
                }
                if (sharePath == null) {
                    _events.tryEmit(MomentDetailUiEvent.ShareFailed(if (payload.isHlsVideo) "Could not convert video" else "Could not download file"))
                    return@launch
                }
                _events.tryEmit(MomentDetailUiEvent.ShareFileReady(sharePath, caption))
            } catch (t: Throwable) {
                Logger.e(throwable = t, tag = TAG) { "shareMedia failed: ${t.message}" }
                _events.tryEmit(MomentDetailUiEvent.ShareFailed(t.message))
            } finally {
                _screenLocal.update { it.copy(isSharingMedia = false) }
            }
        }
    }

    /**
     * "Save current": the visible payload saved through the shared album path ([saveReceived]); an HLS video is remuxed
     * into an MP4 on the way. [isSavingMedia] gates the overflow-menu spinner over all of it.
     */
    @OptIn(ExperimentalEncodingApi::class)
    private fun saveMedia(payloadKey: String) {
        if (_screenLocal.value.isSavingMedia) return
        val moment = uiState.value.moment ?: return
        val payload = moment.payloads.firstOrNull { it.key == payloadKey } ?: return
        val ivString = payload.iv ?: run {
            Logger.e(tag = TAG) { "saveMedia: payload $payloadKey has no IV" }
            _events.tryEmit(MomentDetailUiEvent.MediaSaveFailed("Payload missing key header"))
            return
        }
        val keyHeader = KeyHeader(ivString.bytes, moment.keyHeader.aesKey)

        _screenLocal.update { it.copy(isSavingMedia = true) }
        viewModelScope.launch {
            try {
                val saved = withContext(ioDispatcher) {
                    albumSaver.saveReceived(payloadReader, fileOperationsProvider, moment.driveId, moment.fileId, payload, keyHeader, moment.userDateMs)
                }
                when (saved) {
                    is AlbumSaveResult.Saved -> _events.tryEmit(MomentDetailUiEvent.MediaSaved(saved.location))
                    AlbumSaveResult.Cancelled -> Unit
                    AlbumSaveResult.WriteFailed -> _events.tryEmit(
                        MomentDetailUiEvent.MediaSaveFailed(if (payload.isHlsVideo) "Could not convert video" else "Could not download file"),
                    )
                    is AlbumSaveResult.Refused -> _events.tryEmit(MomentDetailUiEvent.MediaSaveRefused(saved))
                }
            } catch (t: Throwable) {
                Logger.w(throwable = t, tag = TAG) { "saveMedia failed file=${moment.fileId} key=$payloadKey" }
                _events.tryEmit(MomentDetailUiEvent.MediaSaveFailed(t.failureText()))
            } finally {
                _screenLocal.update { it.copy(isSavingMedia = false) }
            }
        }
    }

    private fun toggleMomentReaction(emoji: String) {
        viewModelScope.launch {
            try {
                momentsSource.toggleReactionOnMoment(momentId, emoji)
            } catch (t: Throwable) {
                Logger.e(throwable = t, tag = TAG) {
                    "toggleReactionOnMoment failed: ${t.message}"
                }
                _events.tryEmit(MomentDetailUiEvent.ReactionFailed(t.message))
            }
        }
    }

    private fun toggleCommentReaction(commentId: Uuid, emoji: String) {
        viewModelScope.launch {
            try {
                momentsSource.toggleReactionOnComment(commentId, emoji)
            } catch (t: Throwable) {
                Logger.e(throwable = t, tag = TAG) {
                    "toggleReactionOnComment failed: ${t.message}"
                }
                _events.tryEmit(MomentDetailUiEvent.ReactionFailed(t.message))
            }
        }
    }

    private fun saveDescriptionEdit() {
        val local = _screenLocal.value
        if (local.isSavingDescription) return
        val moment = uiState.value.moment ?: return
        // Owner-only — the action dispatcher already gates StartEditDescription
        // on isMine, but re-check here so a stale UI can't slip a save through.
        if (!uiState.value.isMine) return

        // updateMoment guards against a stale write via the version tag; if we
        // don't have one yet (still-optimistic local post), bail rather than
        // racing the in-flight initial send.
        val versionTag = moment.versionTag
        if (versionTag == null) {
            _events.tryEmit(
                MomentDetailUiEvent.DescriptionEditFailed(
                    "Moment is still being posted — try again in a moment."
                )
            )
            return
        }

        val description = local.descriptionDraft.trim()

        _screenLocal.update { it.copy(isSavingDescription = true) }
        viewModelScope.launch {
            try {
                momentsSource.editDescription(moment = moment, versionTag = versionTag, description = description)
                _screenLocal.update {
                    it.copy(
                        isEditingDescription = false,
                        descriptionDraft = "",
                        isSavingDescription = false,
                    )
                }
            } catch (t: Throwable) {
                Logger.e(throwable = t, tag = TAG) { "updateMoment failed: ${t.message}" }
                _screenLocal.update { it.copy(isSavingDescription = false) }
                _events.tryEmit(MomentDetailUiEvent.DescriptionEditFailed(t.message))
            }
        }
    }

    private fun deleteMoment() {
        if (_screenLocal.value.isDeletingMoment) return
        _screenLocal.update { it.copy(isDeletingMoment = true) }
        viewModelScope.launch {
            try {
                momentsSource.deleteMoment(momentId)
                // Optimistic delete already removed the moment from the feed;
                // surface the event so the screen pops back to the feed
                // without waiting for a follow-up state read.
                _events.tryEmit(MomentDetailUiEvent.MomentDeleted)
            } catch (t: Throwable) {
                Logger.e(throwable = t, tag = TAG) { "deleteMoment failed: ${t.message}" }
                _screenLocal.update { it.copy(isDeletingMoment = false) }
                _events.tryEmit(MomentDetailUiEvent.DeleteFailed(t.message))
            }
        }
    }
}
