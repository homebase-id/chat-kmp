package id.homebase.chat.conversationlist

import id.homebase.api.client.eventbus.BackendEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.resources.StringResource
import kotlin.uuid.Uuid

/**
 * Says a moment action went once the server has every message it sent ([Action.expect]), and only for an action that
 * ended well ([Action.arm]); a dropped send says nothing here, since its bubble shows the failure and Retry.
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

    fun action(message: StringResource) = Action(message)

    inner class Action(private val message: StringResource) {
        private val waiting = HashSet<Uuid>()
        private var armed = false
        private var over = false

        /** Before the send, so a fast upload can't finish first. */
        suspend fun expect(messageId: Uuid) = mutex.withLock {
            waiting += messageId
            actionsById[messageId] = this
        }

        suspend fun arm() = mutex.withLock {
            armed = true
            showIfDone()
        }

        suspend fun cancel() = mutex.withLock {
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
