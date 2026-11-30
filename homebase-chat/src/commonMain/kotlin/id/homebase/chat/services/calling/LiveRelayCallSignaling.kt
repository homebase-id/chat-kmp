package id.homebase.chat.services.calling

import co.touchlab.kermit.Logger
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.liverelay.LiveRelayPush
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

typealias LiveRelaySend = suspend (
    channelKey: String,
    recipients: List<String>,
    blob: String,
    push: LiveRelayPush?,
) -> Boolean

class LiveRelayCallSignaling(
    selfOdinId: String,
    private val relay: LiveRelaySend,
    eventBus: EventBus,
) : CallSignaling {
    private val ownChannel = CallChannel.keyFor(selfOdinId)
    // Each relay() call is a separate HTTP connection; without serialization a hangup POST can be overtaken by an
    // ICE POST that was already on the wire on another connection, overwriting the hangup in the relay's last-value store.
    private val sendLock = Mutex()

    override val incoming: Flow<InboundSignal> = eventBus.events
        .filterIsInstance<BackendEvent.LiveRelayReceived>()
        .filter { it.channelKey.equals(ownChannel, ignoreCase = true) }
        .mapNotNull { event ->
            val signal = CallSignalCodec.decode(event.blob)
            if (signal == null) {
                Logger.w(tag = TAG) { "dropping undecodable blob from=${event.senderOdinId.domainName}" }
                return@mapNotNull null
            }
            Logger.i(tag = TAG) { "recv ${signal::class.simpleName} call=${signal.callId} from=${event.senderOdinId.domainName}" }
            InboundSignal(event.senderOdinId.domainName, signal, event.receivedAt)
        }

    override suspend fun send(outbound: OutboundSignal) {
        sendLock.withLock {
            // NonCancellable: a cancelled IceSender must finish its HTTP round trip before releasing the lock,
            // otherwise the hangup that follows could be overtaken on the wire by the half-sent ICE POST.
            withContext(NonCancellable) {
                val push = outbound.push?.let {
                    LiveRelayPush(kind = it.kind.wire, typeId = it.typeId, tagId = it.tagId, unEncryptedMessage = it.message)
                }
                val accepted = relay(outbound.channelKey, listOf(outbound.peer), CallSignalCodec.encode(outbound.signal), push)
                // A refused offer means nobody can ring; refused candidates throw so the sender retries; a refused hangup is only logged.
                if (!accepted && outbound.signal is CallSignal.Offer) {
                    throw CallEngineException(FailReason.NoRoute, "relay refused the offer")
                }
                check(accepted || outbound.signal !is CallSignal.Ice) { "relay refused the candidates" }
            }
        }
    }
}

private const val TAG = "CallSignaling"
