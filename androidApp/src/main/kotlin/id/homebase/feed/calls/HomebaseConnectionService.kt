package id.homebase.feed.calls

import android.annotation.SuppressLint
import android.content.ComponentName
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.OutcomeReceiver
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import androidx.annotation.RequiresApi
import co.touchlab.kermit.Logger
import id.homebase.chat.services.calling.AudioRoute
import id.homebase.chat.services.calling.CallEndReason
import id.homebase.chat.services.calling.CallPhase
import id.homebase.chat.services.calling.CallService
import id.homebase.chat.services.calling.TelecomCallAudio
import id.homebase.chat.services.calling.isRingingFor
import java.util.concurrent.ConcurrentHashMap
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Self-managed Telecom registration for incoming and outgoing calls: gives the OS the call (audio focus, Bluetooth,
 * "in a call" state) while the app keeps its own UI and its own notification.
 */
class HomebaseConnectionService : ConnectionService(), KoinComponent {
    private val callService: CallService by inject()

    override fun onCreateIncomingConnection(
        account: PhoneAccountHandle?,
        request: ConnectionRequest?,
    ): Connection {
        val extras = request?.extras?.getBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS)
        val callId = extras?.getString(IncomingCallNotifier.EXTRA_CALL_ID).orEmpty()
        val label = extras?.getString(EXTRA_LABEL).orEmpty()
        if (!stillRinging(callId)) {
            Logger.i(tag = TAG) { "telecom incoming call=$callId cancelled: no longer ringing" }
            return Connection.createCanceledConnection()
        }
        val connection = object : CallConnection(callId, label) {
            override fun onShowIncomingCallUi() {
                val ringing = stillRinging(callId)
                Logger.i(tag = TAG) { "telecom onShowIncomingCallUi call=$callId stillRinging=$ringing" }
                if (ringing) IncomingCallNotifier(applicationContext).show(callId, labels[callId] ?: label)
            }
            override fun onAnswer() {
                Logger.i(tag = TAG) { "telecom onAnswer call=$callId" }
                answer(callId)
            }
            override fun onReject() {
                Logger.i(tag = TAG) { "telecom onReject call=$callId" }
                if (callService.state.value.callId == callId) callService.decline()
                end(callId, DisconnectCause.REJECTED)
            }
        }.apply { setRinging() }
        hold(callId, connection)
        return connection
    }

    override fun onCreateOutgoingConnection(account: PhoneAccountHandle?, request: ConnectionRequest?): Connection {
        val extras = request?.outgoingExtras()
        val callId = extras?.getString(IncomingCallNotifier.EXTRA_CALL_ID).orEmpty()
        val state = callService.state.value
        if (state.callId != callId || !state.isActive) {
            Logger.i(tag = TAG) { "telecom outgoing call=$callId cancelled: no longer active" }
            return Connection.createCanceledConnection()
        }
        val connection = CallConnection(callId, extras?.getString(EXTRA_LABEL).orEmpty()).apply { setDialing() }
        hold(callId, connection)
        if (state.phase == CallPhase.Connected) connection.setActive()
        return connection
    }

    // The call goes on without Telecom, as it did before outgoing calls were reported: another app's call can refuse it.
    override fun onCreateOutgoingConnectionFailed(account: PhoneAccountHandle?, request: ConnectionRequest?) {
        val callId = request?.outgoingExtras()?.getString(IncomingCallNotifier.EXTRA_CALL_ID)
        Logger.w(tag = TAG) { "telecom refused outgoing call=$callId" }
    }

    // Not device-verified which shape Telecom hands placeCall's EXTRA_OUTGOING_CALL_EXTRAS over in, so both are read.
    private fun ConnectionRequest.outgoingExtras(): Bundle? = extras?.let { it.getBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS) ?: it }

    private fun hold(callId: String, connection: CallConnection) {
        connections[callId] = connection
        TelecomCallAudio.holdsCall = true
        // The router may have routed an outgoing call before Telecom took it.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) getSystemService(AudioManager::class.java).clearCommunicationDevice()
        wanted[callId]?.let { (route, video) ->
            connection.setVideo(video)
            connection.route(route)
        }
    }

    private open inner class CallConnection(private val callId: String, label: String) : Connection() {
        private val audio = TelecomAudio(send = ::send) { route ->
            Logger.i(tag = TAG) { "telecom reported route $route call=$callId" }
            if (callService.state.value.callId == callId) callService.onPlatformRouteChanged(route)
        }

        init {
            connectionProperties = PROPERTY_SELF_MANAGED
            setAddress(Uri.fromParts("homebase", label.ifBlank { "caller" }, null), TelecomManager.PRESENTATION_ALLOWED)
            setCallerDisplayName(label, TelecomManager.PRESENTATION_ALLOWED)
            audioModeIsVoip = true
        }

        // Telecom's default route for a call it holds is the speaker only when the call's video state says video.
        private var video: Boolean? = null

        fun setVideo(video: Boolean) {
            if (this.video == video) return
            this.video = video
            videoState = if (video) VideoProfile.STATE_BIDIRECTIONAL else VideoProfile.STATE_AUDIO_ONLY
        }

        fun route(route: AudioRoute) = audio.request(route)

        private fun send(route: AudioRoute) {
            Logger.i(tag = TAG) { "telecom route $route call=$callId was ${audio.reported}" }
            val endpoint = audio.endpointFor(route)
            if (endpoint != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                requestEndpoint(endpoint)
            } else {
                @Suppress("DEPRECATION")
                setAudioRoute(route.callAudioStateRoute())
            }
        }

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        private fun requestEndpoint(endpoint: CallEndpoint) {
            requestCallEndpointChange(
                endpoint,
                mainExecutor,
                object : OutcomeReceiver<Void, CallEndpointException> {
                    override fun onResult(result: Void?) = Unit
                    override fun onError(error: CallEndpointException) {
                        Logger.w(error, tag = TAG) { "telecom refused endpoint ${endpoint.endpointType} call=$callId" }
                        audio.onRefused()
                    }
                },
            )
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onCallAudioStateChanged(state: CallAudioState?) = audio.onAudioState(state)

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        override fun onCallEndpointChanged(callEndpoint: CallEndpoint) = audio.onEndpoint(callEndpoint)

        @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        override fun onAvailableCallEndpointsChanged(availableEndpoints: List<CallEndpoint>) = audio.onAvailableEndpoints(availableEndpoints)

        override fun onDisconnect() {
            Logger.i(tag = TAG) { "telecom onDisconnect call=$callId" }
            if (callService.state.value.callId == callId) callService.hangup()
            end(callId, DisconnectCause.LOCAL)
        }

        override fun onAbort() {
            Logger.i(tag = TAG) { "telecom onAbort call=$callId" }
            end(callId, DisconnectCause.CANCELED)
        }
    }

    override fun onCreateIncomingConnectionFailed(account: PhoneAccountHandle?, request: ConnectionRequest?) {
        val extras = request?.extras?.getBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS)
        val callId = extras?.getString(IncomingCallNotifier.EXTRA_CALL_ID).orEmpty()
        Logger.w(tag = TAG) { "telecom refused incoming call=$callId stillRinging=${stillRinging(callId)}" }
        if (stillRinging(callId)) {
            IncomingCallNotifier(applicationContext).show(callId, labels[callId] ?: extras?.getString(EXTRA_LABEL).orEmpty())
        }
    }

    private fun stillRinging(callId: String) = callService.state.value.isRingingFor(callId)

    // Background activity launches are blocked on Android 10+, so answer in place whenever the mic is already allowed.
    private fun answer(callId: String) {
        if (!stillRinging(callId)) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            applicationContext.startActivity(IncomingCallNotifier.openIntent(applicationContext, callId, accept = true))
            return
        }
        callService.acceptRinging(this)
    }

    companion object {
        const val EXTRA_LABEL = "id.homebase.feed.CALL_LABEL"
        private const val TAG = "AndroidCall"
        private val connections = ConcurrentHashMap<String, CallConnection>()
        private val wanted = ConcurrentHashMap<String, Pair<AudioRoute, Boolean>>()
        val labels = ConcurrentHashMap<String, String>()

        fun handle(context: Context) = PhoneAccountHandle(ComponentName(context, HomebaseConnectionService::class.java), "homebase-calls")

        fun register(context: Context) {
            val telecom = context.getSystemService(TelecomManager::class.java)
            telecom.registerPhoneAccount(
                PhoneAccount.builder(handle(context), "Homebase")
                    .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED or PhoneAccount.CAPABILITY_VIDEO_CALLING)
                    .build(),
            )
        }

        /** Returns false when Telecom refused, so the caller can post the notification itself. */
        fun reportIncoming(context: Context, callId: String, label: String): Boolean = try {
            context.getSystemService(TelecomManager::class.java).addNewIncomingCall(
                handle(context),
                Bundle().apply { putBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS, callExtras(callId, label)) },
            )
            true
        } catch (e: RuntimeException) {
            // SecurityException, or IllegalArgumentException for an unregistered account; the caller's notification still rings.
            Logger.w(e, tag = TAG) { "telecom addNewIncomingCall refused call=$callId" }
            false
        }

        /** Returns false when Telecom refused; the call then runs without it. */
        // placeCall is anyOf(CALL_PHONE, MANAGE_OWN_CALLS); lint counts the revocable CALL_PHONE although the install-time MANAGE_OWN_CALLS covers a self-managed account.
        @SuppressLint("MissingPermission")
        fun reportOutgoing(context: Context, callId: String, label: String): Boolean = try {
            context.getSystemService(TelecomManager::class.java).placeCall(
                Uri.fromParts("homebase", label.ifBlank { "callee" }, null),
                Bundle().apply {
                    putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle(context))
                    putBundle(TelecomManager.EXTRA_OUTGOING_CALL_EXTRAS, callExtras(callId, label))
                },
            )
            true
        } catch (e: RuntimeException) {
            Logger.w(e, tag = TAG) { "telecom placeCall refused call=$callId" }
            false
        }

        private fun callExtras(callId: String, label: String) = Bundle().apply {
            putString(IncomingCallNotifier.EXTRA_CALL_ID, callId)
            putString(EXTRA_LABEL, label)
        }

        private val main = Handler(Looper.getMainLooper())

        // Telecom calls the connections back on the main thread; the call state's requests join it there, in order.
        private fun onMain(block: () -> Unit) {
            if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
        }

        // No route is sent with it: Telecom routes the call when it goes active, and a request sent alongside can land before that.
        fun setActive(callId: String) = onMain {
            connections[callId]?.setActive()
        }

        // A self-managed call's audio is routed by Telecom, which overrides AudioManager.setCommunicationDevice.
        fun update(callId: String, route: AudioRoute, video: Boolean) = onMain {
            // A yielded glare call can leave another call's connection behind; only this call's counts.
            TelecomCallAudio.holdsCall = connections.containsKey(callId)
            wanted[callId] = route to video
            connections[callId]?.run {
                setVideo(video)
                route(route)
            }
        }

        // Removing first makes the second of Telecom's callback and the call state's own end a no-op.
        fun end(callId: String, cause: Int) = onMain {
            wanted.remove(callId)
            connections.remove(callId)?.let {
                TelecomCallAudio.holdsCall = connections.isNotEmpty()
                Logger.i(tag = TAG) { "telecom end call=$callId cause=$cause" }
                it.setDisconnected(DisconnectCause(cause))
                it.destroy()
            }
        }
    }
}

internal fun CallEndReason.disconnectCause(): Int = when (this) {
    is CallEndReason.Hangup -> if (remote) DisconnectCause.REMOTE else DisconnectCause.LOCAL
    CallEndReason.Declined -> DisconnectCause.REJECTED
    CallEndReason.Missed, CallEndReason.Cancelled -> DisconnectCause.MISSED
    CallEndReason.Busy -> DisconnectCause.BUSY
    is CallEndReason.Failed -> DisconnectCause.ERROR
    CallEndReason.AnsweredElsewhere, CallEndReason.DeclinedElsewhere -> DisconnectCause.ANSWERED_ELSEWHERE
}
