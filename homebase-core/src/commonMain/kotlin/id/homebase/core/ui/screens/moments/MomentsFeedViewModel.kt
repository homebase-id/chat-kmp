package id.homebase.core.ui.screens.moments

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.core.auth.AuthConnectionCoordinator
import id.homebase.core.auth.toConnectionStatus
import id.homebase.core.moments.MomentsAlbumZoom
import id.homebase.core.moments.MomentsPreferences
import id.homebase.core.moments.MomentsViewMode
import id.homebase.core.moments.services.MomentFeedItem
import id.homebase.core.moments.services.MomentsLoad
import id.homebase.core.moments.services.MomentsSource
import id.homebase.core.moments.services.viewMode
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

/**
 * Thin wrapper over a [MomentsSource] for the feed screen.
 *
 * Also surfaces the owner session and connection/sync status the screen needs
 * to render the chat-style header (avatar with status indicators).
 */
class MomentsFeedViewModel(
    val momentsSource: MomentsSource,
    ownerSessionRepository: OwnerSessionRepository,
    authConnectionCoordinator: AuthConnectionCoordinator,
    eventBus: EventBus,
    private val momentsPreferences: MomentsPreferences,
) : ViewModel() {

    private val viewMode = momentsSource.viewMode(momentsPreferences)

    // Seeded from the service's snapshot so a re-entry never shows a first frame with no moments.
    private val _uiState = MutableStateFlow(
        MomentsFeedUiState(
            moments = sortedFor(momentsSource.load.value.moments, viewMode.value),
            viewMode = viewMode.value,
            feedPaneWidth = momentsPreferences.feedPaneWidthDp.value?.dp,
            isLoading = momentsSource.load.value.state == MomentsLoad.State.Loading,
            loadFailed = momentsSource.load.value.state == MomentsLoad.State.Failed,
        )
    )
    val uiState: StateFlow<MomentsFeedUiState> = _uiState.asStateFlow()

    companion object {
        private const val TAG = "MomentsFeedViewModel"
    }

    /**
     * Drop the per-moment upload status entry without removing the moment
     * from the feed. Called when the user dismisses a permanent-Failed
     * overlay — they're acknowledging the failure but keeping the local
     * copy around (compare [deleteFailedMoment], which also rolls back the
     * optimistic write so the moment disappears).
     */
    fun dismissUpload(momentId: Uuid) {
        _uiState.update { state ->
            state.copy(uploadProgress = (state.uploadProgress - momentId).toPersistentMap())
        }
    }

    /**
     * Roll back the optimistic write for a moment whose outbox upload was
     * permanently dropped, then clear the per-moment upload status entry.
     *
     * Why rollback rather than the normal "delete moment" path: a dropped
     * upload never reached the server, so there's nothing to delete remotely
     * and no recipients to notify — the only artefact is the local
     * `DriveMainIndex` row the optimistic write created. The semantically
     * correct undo is exactly what `OptimisticWriter.removeOptimisticFile`
     * does (it checks `isPendingSendTag` is still set so it can't
     * accidentally delete a successfully-delivered moment), and the
     * `OptimisticRollback` it emits is what `MomentsFeedService` is now
     * subscribed to for removing from the in-memory feed.
     */
    /**
     * Fire-and-forget reaction toggle from the feed (double/triple-tap
     * gestures on a moment card). Uses the same toggle semantics as the
     * detail screen — tap-to-add, tap-again-to-remove — so the visual
     * pulse in [id.homebase.core.ui.screens.moments.MomentsScreen] is the
     * user's confirmation that their tap registered, not a strict "added"
     * signal.
     */
    fun addReaction(momentId: Uuid, emoji: String) {
        viewModelScope.launch {
            try {
                momentsSource.toggleReactionOnMoment(momentId, emoji)
            } catch (t: Throwable) {
                Logger.e(throwable = t, tag = TAG) {
                    "addReaction failed for moment=$momentId emoji=$emoji: ${t.message}"
                }
            }
        }
    }

    fun deleteFailedMoment(momentId: Uuid) {
        viewModelScope.launch {
            try {
                momentsSource.discardFailedMoment(momentId)
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) {
                    "deleteFailedMoment: rollback failed for moment=$momentId"
                }
            }
            _uiState.update { state ->
                state.copy(uploadProgress = (state.uploadProgress - momentId).toPersistentMap())
            }
        }
    }

    /**
     * Mark the feed as viewed up to [upTo] (the newest
     * received moment the user has now seen), clearing the unseen-moments nav
     * badge. Fired from `MomentsScreen` on entry and whenever a newer received
     * moment arrives while the screen is open. Monotonic + best-effort — the
     * store no-ops when nothing newer has arrived.
     */
    fun markFeedViewed(upTo: MomentFeedItem) {
        viewModelScope.launch {
            try {
                momentsSource.markViewed(upTo)
            } catch (t: Throwable) {
                Logger.e(throwable = t, tag = TAG) {
                    "markFeedViewed failed for watermark=${upTo.createdMs}: ${t.message}"
                }
            }
        }
    }

    /** Newest first: the source skips what can't be unseen, and an older one can't move the seen-up-to back. */
    fun markShown(moments: List<MomentFeedItem>) {
        viewModelScope.launch {
            try {
                moments.forEach { momentsSource.markShown(it) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Logger.e(throwable = e, tag = TAG) { "markShown failed for ${moments.size} moments" }
            }
        }
    }

    fun setFeedPaneWidth(width: Dp) {
        viewModelScope.launch { momentsPreferences.setFeedPaneWidthDp(width.value) }
    }

    fun setViewMode(mode: MomentsViewMode) {
        viewModelScope.launch {
            momentsPreferences.setViewMode(mode)
        }
    }

    /**
     * Update the album-view zoom level. Session-only — see [MomentsAlbumZoom]
     * for why this isn't routed through [MomentsPreferences].
     */
    fun setAlbumZoom(zoom: MomentsAlbumZoom) {
        _uiState.update { it.copy(albumZoom = zoom) }
    }

    init {
        viewModelScope.launch {
            momentsPreferences.feedPaneWidthDp.collect { dp ->
                _uiState.update { it.copy(feedPaneWidth = dp?.dp) }
            }
        }
        // The service emits in its own canonical order (by userDate). The view
        // mode preference picks between Timeline (sort by post creation) and
        // Album (sort by userDate) — applying the sort here keeps the service
        // ignorant of UI preferences.
        viewModelScope.launch {
            var lastSize = -1
            var lastNewestId: String? = null
            combine(momentsSource.load, viewMode, ::Pair).collect { (load, mode) ->
                val sorted = sortedFor(load.moments, mode)
                _uiState.update {
                    it.copy(
                        moments = sorted,
                        viewMode = mode,
                        isLoading = load.state == MomentsLoad.State.Loading,
                        loadFailed = load.state == MomentsLoad.State.Failed,
                    )
                }
                // Diagnostic: log every size/head change so we can confirm the
                // feed VM is propagating service updates into uiState. Pairs
                // with MomentsFeedService.processIncrementalBatch logs to
                // triangulate a "remote moment didn't appear" report.
                val newest = sorted.firstOrNull()
                val newestId = newest?.id?.toString()
                if (sorted.size != lastSize || newestId != lastNewestId) {
                    Logger.d(tag = TAG) {
                        "uiState moments updated: count=${sorted.size} mode=$mode " +
                            "newest=$newestId sender=${newest?.senderOdinId?.domainName ?: "self"}"
                    }
                    lastSize = sorted.size
                    lastNewestId = newestId
                }
            }
        }

        viewModelScope.launch {
            ownerSessionRepository.user.collect { session ->
                _uiState.update { it.copy(ownerSession = session) }
            }
        }

        viewModelScope.launch {
            authConnectionCoordinator.connectionState.collectLatest { state ->
                _uiState.update { it.copy(connectionStatus = state.toConnectionStatus()) }
            }
        }

        viewModelScope.launch {
            eventBus.events
                .filter {
                    it is BackendEvent.SyncAllStarted ||
                        it is BackendEvent.SyncAllStopped
                }
                .collectLatest { event ->
                    when (event) {
                        is BackendEvent.SyncAllStarted -> _uiState.update {
                            it.copy(driveIsSyncing = true, hasDriveError = false)
                        }

                        is BackendEvent.SyncAllStopped -> _uiState.update {
                            it.copy(
                                driveIsSyncing = false,
                                hasDriveError = event.result is BackendEvent.SyncAllResult.Failure,
                            )
                        }

                        else -> Unit
                    }
                }
        }

        if (momentsSource.offers.uploads) trackUploads(eventBus)
    }

    private fun trackUploads(eventBus: EventBus) {
        // Mirror the post sender's transient source-image cache into UiState
        // so the tile renderer can show the user's selected photo immediately
        // during the "Preparing…" window (placeholder row has no payloads /
        // embedded thumbnail yet). The cache empties as soon as the real
        // optimistic update lands the embedded thumbnail on the row.
        viewModelScope.launch {
            momentsSource.pendingLocalPreviews.collect { previews ->
                _uiState.update { it.copy(pendingLocalPreviews = previews) }
            }
        }

        // Initial Preparing state for a freshly posted moment. The placeholder
        // write fires BatchReceived (tile appears) and then we get this event,
        // which puts the overlay in UploadStatus.Preparing until ItemEnqueued
        // promotes it to Sending. Without this collector the placeholder tile
        // would have no overlay until the outbox got round to enqueueing.
        viewModelScope.launch {
            eventBus.events.filter { it is BackendEvent.PayloadBundlingEvent.Preparing }
                .collect { event ->
                    event as BackendEvent.PayloadBundlingEvent.Preparing
                    _uiState.update { state ->
                        state.copy(
                            uploadProgress = (state.uploadProgress + (event.uniqueId to preparingStatus(state.uploadProgress[event.uniqueId]))).toPersistentMap()
                        )
                    }
                }
        }

        // Track per-moment upload progress via outbox and payload bundling
        // events. Mirrors `ConversationListViewModel`'s collectors — the
        // EventBus events fire globally keyed by `uniqueId`, and moments use
        // `momentUniqueId` as the file's uniqueId, so the lookups line up.
        viewModelScope.launch {
            eventBus.progress.filterIsInstance<BackendEvent.PayloadBundlingEvent.Video.PhaseProgress>()
                .collect { event ->
                    _uiState.update { state ->
                        val next = processingStatus(state.uploadProgress[event.uniqueId], event.phase, event.progress) ?: return@update state
                        state.copy(uploadProgress = (state.uploadProgress + (event.uniqueId to next)).toPersistentMap())
                    }
                }
        }

        viewModelScope.launch {
            eventBus.progress.filterIsInstance<BackendEvent.OutboxEvent.ItemProgress>()
                .collect { event ->
                    _uiState.update { state ->
                        state.copy(
                            uploadProgress = (state.uploadProgress + (event.uniqueId to UploadStatus.Uploading(
                                event.progress / 100f
                            ))).toPersistentMap()
                        )
                    }
                }
        }

        // Once the moment is durably queued, leave "Preparing…" and show the
        // generic "Sending…" spinner. Every video was processed before it was
        // queued; don't move backwards from Uploading/Completed.
        viewModelScope.launch {
            eventBus.events.filter { it is BackendEvent.OutboxEvent.ItemEnqueued }
                .collect { event ->
                    event as BackendEvent.OutboxEvent.ItemEnqueued
                    _uiState.update { state ->
                        val current = state.uploadProgress[event.uniqueId]
                        if (current is UploadStatus.Preparing || current is UploadStatus.Processing) {
                            state.copy(
                                uploadProgress = (state.uploadProgress + (event.uniqueId to UploadStatus.Sending)).toPersistentMap()
                            )
                        } else state
                    }
                }
        }

        viewModelScope.launch {
            eventBus.events.filter { it is BackendEvent.OutboxEvent.ItemCompleted }
                .collect { event ->
                    event as BackendEvent.OutboxEvent.ItemCompleted
                    viewModelScope.launch {
                        _uiState.update { state ->
                            state.copy(
                                uploadProgress = (state.uploadProgress + (event.uniqueId to UploadStatus.Completed)).toPersistentMap()
                            )
                        }
                        delay(800)
                        _uiState.update { state ->
                            state.copy(
                                uploadProgress = (state.uploadProgress - event.uniqueId).toPersistentMap()
                            )
                        }
                    }
                }
        }

        // ItemFailed = a single attempt failed; the outbox is expected to
        // retry. Surface a transient "Retrying…" state so the user knows the
        // moment hasn't actually shipped — clearing the overlay (chat's
        // behavior) makes the tile look indistinguishable from a successful
        // post until the next ItemProgress arrives, which on slow networks
        // can be tens of seconds. The next ItemProgress collector above
        // naturally overwrites this with Uploading on a retry.
        viewModelScope.launch {
            eventBus.events.filter { it is BackendEvent.OutboxEvent.ItemFailed }
                .collect { event ->
                    event as BackendEvent.OutboxEvent.ItemFailed
                    _uiState.update { state ->
                        state.copy(
                            uploadProgress = (state.uploadProgress + (event.uniqueId to UploadStatus.Failed(
                                permanent = false
                            ))).toPersistentMap()
                        )
                    }
                }
        }

        // OutboxItemDropped = the outbox gave up after max retries. Terminal:
        // no more auto-retry will happen this session. Surface a permanent
        // failure state — the user's optimistic-write copy still sits in the
        // feed (it's local-only at this point), but the overlay makes it
        // obvious delivery didn't happen.
        viewModelScope.launch {
            eventBus.events.filter { it is BackendEvent.OutboxEvent.OutboxItemDropped }
                .collect { event ->
                    event as BackendEvent.OutboxEvent.OutboxItemDropped
                    _uiState.update { state ->
                        state.copy(
                            uploadProgress = (state.uploadProgress + (event.uniqueId to UploadStatus.Failed(
                                permanent = true
                            ))).toPersistentMap()
                        )
                    }
                }
        }
    }

    private fun sortedFor(list: List<MomentFeedItem>, mode: MomentsViewMode): List<MomentFeedItem> = when (mode) {
        // Reels mirrors Timeline ordering — newest posted first.
        MomentsViewMode.Timeline,
        MomentsViewMode.Reels -> list.sortedByDescending { it.createdMs }
        MomentsViewMode.Album -> list.sortedByDescending { it.userDateMs }
    }
}
