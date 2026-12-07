package id.homebase.feed.calls

import android.content.Context
import co.touchlab.kermit.Logger
import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.common.OdinId
import id.homebase.chat.services.calling.CallEndReason
import id.homebase.chat.services.calling.CallPhase
import id.homebase.chat.services.calling.CallRingCoordinator
import id.homebase.chat.services.calling.CallRingSink
import id.homebase.chat.services.calling.CallService
import id.homebase.core.notifications.CallPushRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach

/** Android glue: ring pushes to notification + Telecom, and a foreground service while a call is live. */
class AndroidCallCoordinator(
    private val context: Context,
    private val callService: CallService,
    private val contacts: ContactInfoGateway,
    private val scope: CoroutineScope,
) {
    fun start() {
        if (!callService.available) return
        runCatching { HomebaseConnectionService.register(context) }
        val coordinator = CallRingCoordinator(
            target = callService,
            transitions = callService.transitions,
            sink = AndroidCallRingSink(context),
            labelFor = { contacts.displayName(OdinId(it)) },
            scope = scope,
        )
        CallPushRouter.handler = coordinator
        coordinator.start()
        callService.state
            .mapNotNull { state ->
                // Before the answer the call state's route is a placeholder; Telecom's own ringing route stands.
                state.callId?.takeIf { state.isActive && state.phase != CallPhase.Incoming }?.let { Triple(it, state.media.route, state.placedWithVideo || state.media.localVideo) }
            }
            .distinctUntilChanged()
            .onEach { (callId, route, video) -> HomebaseConnectionService.update(callId, route, video) }
            .launchIn(scope)
    }
}

private class AndroidCallRingSink(private val context: Context) : CallRingSink {
    private val notifier = IncomingCallNotifier(context)
    private var foregroundRunning = false

    override fun ring(callId: String, label: String) {
        val first = HomebaseConnectionService.labels.put(callId, label) == null
        if (first && HomebaseConnectionService.reportIncoming(context, callId, label)) {
            Logger.i(tag = "AndroidCall") { "ring call=$callId via=telecom ${notifier.interruptionState()}" }
            return
        }
        Logger.i(tag = "AndroidCall") { "ring call=$callId via=notification first=$first" }
        notifier.show(callId, label)
    }

    override fun dialing(callId: String, peer: String) {
        val viaTelecom = HomebaseConnectionService.reportOutgoing(context, callId, peer)
        Logger.i(tag = "AndroidCall") { "dialing call=$callId viaTelecom=$viaTelecom" }
    }

    override fun stopRinging(callId: String) = notifier.cancel(callId, reason = "stopRinging")

    override fun connected(callId: String) = HomebaseConnectionService.setActive(callId)

    override fun ended(callId: String, reason: CallEndReason) {
        HomebaseConnectionService.labels.remove(callId)
        notifier.cancel(callId, reason = "ended")
        HomebaseConnectionService.end(callId, reason.disconnectCause())
    }

    override fun setLive(live: Boolean, video: Boolean, callId: String?) {
        if (live) {
            runCatching { CallForegroundService.start(context, video, callId, callId?.let { HomebaseConnectionService.labels[it] }) }
                .onSuccess { foregroundRunning = true }
                .onFailure { Logger.w(it, "AndroidCall") { "foreground service refused" } }
        } else if (foregroundRunning) {
            CallForegroundService.stop(context)
            foregroundRunning = false
        }
    }
}
