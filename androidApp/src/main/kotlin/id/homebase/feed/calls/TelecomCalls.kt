package id.homebase.feed.calls

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.telecom.DisconnectCause
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlResult
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallEndpointCompat
import androidx.core.telecom.CallException
import androidx.core.telecom.CallsManager
import co.touchlab.kermit.Logger
import id.homebase.chat.services.calling.AudioRoute
import id.homebase.chat.services.calling.CallEndReason
import id.homebase.chat.services.calling.CallPhase
import id.homebase.chat.services.calling.CallService
import id.homebase.chat.services.calling.TelecomCallAudio
import id.homebase.chat.services.calling.isRingingFor
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Gives the OS each call through core-telecom while the app keeps its own UI; main thread only. */
internal class TelecomCalls(
    context: Context,
    private val callService: CallService,
    private val notifier: IncomingCallNotifier,
    private val scope: CoroutineScope,
) {
    private val context = context.applicationContext
    // Lazy: CallsManager throws on a device without Telecom, and register() runs guarded.
    private val manager by lazy { CallsManager(context) }
    private val calls = HashMap<String, TelecomCall>()
    private val wanted = HashMap<String, Pair<AudioRoute, Boolean>>()
    val labels = ConcurrentHashMap<String, String>()

    fun register() {
        // The account the app registered before core-telecom; Telecom keeps it until it is removed.
        context.getSystemService(TelecomManager::class.java)
            .unregisterPhoneAccount(PhoneAccountHandle(ComponentName(context, "id.homebase.feed.calls.HomebaseConnectionService"), "homebase-calls"))
        manager.registerAppWithTelecom(CallsManager.CAPABILITY_BASELINE or CallsManager.CAPABILITY_SUPPORTS_VIDEO_CALLING)
    }

    fun reportIncoming(callId: String, label: String) = add(callId, label, incoming = true)

    fun reportOutgoing(callId: String, label: String) = add(callId, label, incoming = false)

    private fun add(callId: String, label: String, incoming: Boolean) = onMain {
        val video = callService.state.value.placedWithVideo
        val attributes = CallAttributesCompat(
            displayName = label,
            address = Uri.fromParts("homebase", label.ifBlank { if (incoming) "caller" else "callee" }, null),
            direction = if (incoming) CallAttributesCompat.DIRECTION_INCOMING else CallAttributesCompat.DIRECTION_OUTGOING,
            callType = callType(video),
            callCapabilities = 0,
        )
        try {
            manager.addCall(
                attributes,
                onAnswer = { answer(callId) },
                onDisconnect = { cause -> onTelecomDisconnect(callId, cause) },
                onSetActive = {},
                onSetInactive = {},
            ) { onAdded(callId, incoming, video) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The call goes on without Telecom.
            Logger.w(e, tag = TAG) { "telecom refused call=$callId incoming=$incoming" }
            if (incoming && stillRinging(callId)) notifier.show(callId, labels[callId] ?: label)
        } finally {
            release(callId)
        }
    }

    private fun CallControlScope.onAdded(callId: String, incoming: Boolean, video: Boolean) {
        val state = callService.state.value
        val current = if (incoming) stillRinging(callId) else state.callId == callId && state.isActive
        if (!current) {
            Logger.i(tag = TAG) { "telecom call=$callId cancelled: no longer ${if (incoming) "ringing" else "active"}" }
            launch { disconnect(DisconnectCause(DisconnectCause.LOCAL)) }
            return
        }
        val call = TelecomCall(callId, incoming, video, this)
        calls[callId] = call
        TelecomCallAudio.holdsCall = true
        Logger.i(tag = TAG) { "telecom added call=$callId incoming=$incoming video=$video" }
        if (incoming) {
            notifier.show(callId, labels[callId].orEmpty())
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // The router routed the call before Telecom took it; a ringing call's clear would cut a voice note's earpiece.
            context.getSystemService(AudioManager::class.java).clearCommunicationDevice()
        }
        wanted[callId]?.let { (route, wantsVideo) -> call.want(route, wantsVideo) }
        call.startFollowing()
        if (state.phase == CallPhase.Connected) call.connected()
    }

    private fun onTelecomDisconnect(callId: String, cause: DisconnectCause) {
        Logger.i(tag = TAG) { "telecom onDisconnect call=$callId cause=${cause.code}" }
        if (release(callId) == null || callService.state.value.callId != callId) return
        if (cause.code == DisconnectCause.REJECTED) callService.decline() else callService.hangup()
    }

    private fun release(callId: String): TelecomCall? = calls.remove(callId)?.also {
        it.stopFollowing()
        wanted.remove(callId)
        TelecomCallAudio.holdsCall = calls.isNotEmpty()
    }

    private fun stillRinging(callId: String) = callService.state.value.isRingingFor(callId)

    // Background activity launches are blocked on Android 10+, so answer in place whenever the mic is already allowed.
    // core-telecom makes the call active when this returns; a throw drops Telecom's call and the app's ring goes on.
    private fun answer(callId: String) {
        Logger.i(tag = TAG) { "telecom onAnswer call=$callId" }
        if (!stillRinging(callId)) throw CallException(CallException.ERROR_CALL_IS_NOT_BEING_TRACKED)
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            context.startActivity(IncomingCallNotifier.openIntent(context, callId, accept = true))
            throw CallException(CallException.ERROR_CALL_NOT_PERMITTED_AT_PRESENT_TIME)
        }
        callService.acceptRinging(context)
    }

    // No route is sent with it: Telecom routes the call when it goes active, and a request sent alongside can land before that.
    fun setActive(callId: String) = onMain { calls[callId]?.connected() }

    fun update(callId: String, route: AudioRoute, video: Boolean) = onMain {
        // A yielded glare call can leave another call behind; only this call's counts.
        TelecomCallAudio.holdsCall = calls.containsKey(callId)
        wanted[callId] = route to video
        calls[callId]?.want(route, video)
    }

    // Releasing first makes the second of Telecom's callback and the call state's own end a no-op.
    fun end(callId: String, cause: Int) = onMain {
        release(callId)?.let {
            Logger.i(tag = TAG) { "telecom end call=$callId cause=$cause" }
            it.disconnect(cause)
        }
    }

    private fun onMain(block: suspend CoroutineScope.() -> Unit) {
        scope.launch(Dispatchers.Main.immediate, block = block)
    }

    private inner class TelecomCall(
        private val callId: String,
        private val incoming: Boolean,
        private var video: Boolean,
        private val control: CallControlScope,
    ) {
        private val audio = TelecomAudio(send = ::send) { route ->
            Logger.i(tag = TAG) { "telecom reported route $route call=$callId" }
            if (callService.state.value.callId == callId) callService.onPlatformRouteChanged(route)
        }

        // A child of the call's scope: the call's addCall returns only once it is cancelled.
        private var following: Job? = null

        // After the wanted route is applied: Telecom's endpoints are already queued, and a first report with no request would be shown.
        fun startFollowing() {
            following = control.launch {
                combine(control.currentCallEndpoint, control.availableEndpoints, ::Pair).collect { (current, available) ->
                    audio.onEndpoints(current, available)
                }
            }
        }

        fun stopFollowing() = following?.cancel()

        // Telecom's default route for a call it holds is the speaker only when the call's type says video.
        fun want(route: AudioRoute, video: Boolean) {
            if (video != this.video) {
                this.video = video
                ask("call type video=$video") { control.requestCallType(callType(video)) }
            }
            audio.request(route)
        }

        fun connected() = ask("active") { if (incoming) control.answer(callType(video)) else control.setActive() }

        fun disconnect(cause: Int) = ask("disconnect") { control.disconnect(DisconnectCause(cause)) }

        private fun send(endpoint: CallEndpointCompat) {
            Logger.i(tag = TAG) { "telecom route ${endpoint.type} call=$callId was ${audio.reported}" }
            ask("endpoint ${endpoint.type}", onRefused = audio::onRefused) { control.requestEndpointChange(endpoint) }
        }

        private fun ask(what: String, onRefused: () -> Unit = {}, op: suspend () -> CallControlResult) {
            control.launch {
                // A throw here would cancel the call's addCall without disconnecting it.
                val result = try {
                    op()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(e, tag = TAG) { "telecom failed $what call=$callId" }
                    CallControlResult.Error(CallException.ERROR_UNKNOWN)
                }
                if (result is CallControlResult.Error) {
                    Logger.w(tag = TAG) { "telecom refused $what call=$callId code=${result.errorCode}" }
                    onRefused()
                }
            }
        }
    }

    private companion object {
        const val TAG = "AndroidCall"
    }
}

private fun callType(video: Boolean) = if (video) CallAttributesCompat.CALL_TYPE_VIDEO_CALL else CallAttributesCompat.CALL_TYPE_AUDIO_CALL

// Android 14+'s CallControl.disconnect throws for any cause but these four.
internal fun CallEndReason.disconnectCause(): Int = when (this) {
    is CallEndReason.Hangup -> if (remote) DisconnectCause.REMOTE else DisconnectCause.LOCAL
    CallEndReason.Declined, CallEndReason.DeclinedElsewhere -> DisconnectCause.REJECTED
    CallEndReason.Missed, CallEndReason.Cancelled -> DisconnectCause.MISSED
    CallEndReason.Busy, CallEndReason.AnsweredElsewhere -> DisconnectCause.REMOTE
    is CallEndReason.Failed -> DisconnectCause.LOCAL
}
