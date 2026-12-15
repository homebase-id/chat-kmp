package id.homebase.chat.conversationlist

import id.homebase.api.client.eventbus.BackendEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import kotlin.uuid.Uuid

/**
 * Says a moment action went once the server has every message it sent, and only for an action that ended well; a
 * dropped send says nothing here, since its bubble shows the failure and Retry.
 */
internal class MomentSendConfirmations(
    scope: CoroutineScope,
    events: Flow<BackendEvent>,
    private val chatDrive: Uuid,
    private val show: (StringResource) -> Unit,
) {
    private val mutex = Mutex()
    private val actionsById = HashMap<Uuid, Action>()

    init {
        scope.launch {
            events.collect { event ->
                when (event) {
                    is BackendEvent.OutboxEvent.ItemCompleted ->
                        if (event.driveId == chatDrive) settle(event.uniqueId, dropped = false)
                    is BackendEvent.OutboxEvent.OutboxItemDropped ->
                        if (event.driveId == chatDrive) settle(event.uniqueId, dropped = true)
                    else -> Unit
                }
            }
        }
    }

    /**
     * Runs [block], which passes each message id to `onSending` before sending it, so a fast upload can't finish
     * first; [message] shows once all have gone, if [wentWell] says the action did.
     */
    suspend fun <T> track(
        message: StringResource,
        wentWell: (T) -> Boolean,
        block: suspend (onSending: suspend (messageId: Uuid) -> Unit) -> T,
    ): T {
        val action = Action(message)
        var armed = false
        try {
            return block(action::expect).also { armed = wentWell(it) }
        } finally {
            withContext(NonCancellable) { mutex.withLock { if (armed) action.arm() else action.cancel() } }
        }
    }

    private inner class Action(private val message: StringResource) {
        private val waiting = HashSet<Uuid>()
        private var armed = false
        private var over = false

        suspend fun expect(messageId: Uuid) = mutex.withLock {
            waiting += messageId
            actionsById[messageId] = this
        }

        fun arm() {
            armed = true
            showIfDone()
        }

        fun cancel() {
            over = true
            waiting.forEach(actionsById::remove)
            waiting.clear()
        }

        fun settled(messageId: Uuid, dropped: Boolean) {
            waiting -= messageId
            if (dropped) over = true
            showIfDone()
        }

        private fun showIfDone() {
            if (!armed || over || waiting.isNotEmpty()) return
            over = true
            show(message)
        }
    }

    private suspend fun settle(messageId: Uuid, dropped: Boolean) = mutex.withLock {
        actionsById.remove(messageId)?.settled(messageId, dropped)
    }
}
