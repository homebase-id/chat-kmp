package id.homebase.core.ui.screens.location.history

import id.homebase.api.sync.FirstSync
import id.homebase.api.sync.database.BufferedLocationPoint

data class LocationHistoryUiState(
    /** Device-local midnight of the shown day, epoch ms. */
    val dayStartMs: Long = 0L,
    val traces: List<DeviceTrace> = emptyList(),
    val isLoading: Boolean = true,
    val firstSync: FirstSync = FirstSync.Ended,
    val showMapTiles: Boolean = false,
    /** Whether personal location history is on — drives the empty-state "turn on tracking" hint. */
    val allowLocationHistory: Boolean = false,
    /** Peer mode: the contact's last known position, whichever day is shown. */
    val peerLastFix: BufferedLocationPoint? = null,
    val ownLastFix: BufferedLocationPoint? = null,
) {
    val emptyCenter: BufferedLocationPoint? get() = peerLastFix ?: ownLastFix
}

sealed interface LocationHistoryUiAction {
    data class SelectDay(val dayStartMs: Long) : LocationHistoryUiAction
    data object PreviousDay : LocationHistoryUiAction
    data object NextDay : LocationHistoryUiAction

    /** Soft-delete all location history for the currently-shown day, then refresh it empty. */
    data object DeleteHistoryForDay : LocationHistoryUiAction

    data object SyncAgain : LocationHistoryUiAction
}
