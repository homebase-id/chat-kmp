package id.homebase.photobase.ui

import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * Photos' saves that ended after their gallery closed, for the app's own snackbar (AppNavHost) to show. Kept until
 * it takes them, so one that lands between screens isn't lost.
 */
object OutlivedSaves {
    private val queue = Channel<PhotoGalleryEvent.SaveOutcome>(Channel.BUFFERED)
    val outcomes: Flow<PhotoGalleryEvent.SaveOutcome> = queue.receiveAsFlow()

    fun offer(outcome: PhotoGalleryEvent.SaveOutcome): Boolean = queue.trySend(outcome).isSuccess
}

/** Says how a save ended; a refusal is the caller's to offer another way. */
suspend fun SnackbarHostState.showSaveOutcome(outcome: PhotoGalleryEvent.SaveOutcome) = show(outcome) {}
