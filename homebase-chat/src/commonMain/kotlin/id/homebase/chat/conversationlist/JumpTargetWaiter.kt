package id.homebase.chat.conversationlist

import co.touchlab.kermit.Logger
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

/** Only a notification tap waits at once: it announces something not synced yet. Any other jump asks our server first. */
fun shouldWaitForJumpTarget(trigger: ConversationLoadTrigger): Boolean =
    trigger == ConversationLoadTrigger.NotificationResolved

/**
 * Waits for a sync to bring a message that isn't on this device, one our server has or a notification announced. A deleted
 * one never gets here: `mapToMessageData` maps a soft-deleted header to a non-null `MessageUiModel(isDeleted = true)`.
 */
class JumpTargetWaiter(
    private val arrivals: Flow<Unit>,
    private val isMessageLocal: suspend (messageId: Uuid) -> Boolean,
    private val requestSync: suspend (messageId: Uuid) -> Unit,
    private val timeout: Duration = DEFAULT_TIMEOUT,
) {

    /** False when it didn't come in time. */
    suspend fun awaitArrival(conversationId: Uuid, messageId: Uuid): Boolean {
        val start = TimeSource.Monotonic.markNow()
        Logger.i(tag = NOTIF_TAP) {
            "message stage: convo=$conversationId msg=$messageId NOT in local DB — " +
                "waiting up to ${timeout.inWholeSeconds}s (no row at all, so not a tombstone/deletion)"
        }
        requestSync(messageId)

        val arrived = withTimeoutOrNull(timeout) {
            // A round reporting Completed with 0 records is the false negative this whole
            // wait exists for, so nothing short of elapsed time may terminate it.
            merge(arrivals, subscriptionRaceBackstop()).first { isMessageLocal(messageId) }
            true
        } != null

        val waited = start.elapsedNow().inWholeMilliseconds
        if (arrived) {
            Logger.i(tag = NOTIF_TAP) { "message stage: convo=$conversationId msg=$messageId landed after ${waited}ms" }
        } else {
            Logger.w(tag = NOTIF_TAP) {
                "message stage: convo=$conversationId msg=$messageId still absent after ${waited}ms — reporting 'hasn't arrived yet'"
            }
        }
        return arrived
    }

    // `arrivals` is a plain Flow, so a row landing before the collector subscribes emits into
    // the void and nothing re-checks until the next signal — which may never come.
    // ponytail: fixed interval; drop this if `arrivals` becomes a SharedFlow we can hook with
    // `onSubscription`.
    private fun subscriptionRaceBackstop(): Flow<Unit> = flow {
        while (true) {
            delay(POLL_INTERVAL)
            emit(Unit)
        }
    }

    companion object {
        private const val NOTIF_TAP = "NotifTap"
        internal val POLL_INTERVAL: Duration = 1.seconds
        val DEFAULT_TIMEOUT: Duration = 15.seconds
    }
}
