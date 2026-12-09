package id.homebase.core.calling

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** Implemented in Swift: reports calls to CallKit so iOS shows the system call UI and owns the audio session. */
interface CallKitBridge {
    /** False where the OS cannot host a CallKit call: the iOS Simulator has no in-call UI, so callservicesd disconnects an outgoing call about a second after it starts. */
    fun hostsOutgoingCalls(): Boolean

    fun reportOutgoing(callId: String, handle: String, video: Boolean)
    fun reportConnected(callId: String)
    /** The ring push does not say whether the call is video; the offer does, so CallKit's call is updated once it lands. */
    fun reportVideo(callId: String, video: Boolean)
    /** The ring push only carries the caller's odinId; the contact's display name replaces it once resolved. */
    fun reportCaller(callId: String, label: String)
    fun reportEnded(callId: String, remoteEnded: Boolean)
    /** Another device of this identity took or declined the call, so CallKit records it as handled elsewhere instead of missed. */
    fun reportEndedElsewhere(callId: String, declined: Boolean)
    /** The user accepted a call CallKit is still ringing from inside the app; CallKit must answer it too or it never activates the audio session. */
    fun requestAnswer(callId: String)
    /** The user ended the call from inside the app; CallKit ends it through a CXEndCallAction so its UI and history match. */
    fun requestEnd(callId: String)
}

/** Implemented in Kotlin: what CallKit's answer/end buttons do. */
interface CallKitActions {
    fun accept(callId: String)
    fun endOrDecline(callId: String)
    fun setMuted(muted: Boolean)
}

/** Implemented in Swift: shows the call in the system PiP window; AVKit's video-call content source has no Kotlin binding. */
interface CallPictureInPictureBridge {
    /**
     * [remoteTrack] is the WebRTC RTCVideoTrack. With [inset], returns the RTCVideoRenderer the caller feeds the camera into,
     * shown as an inset. PiP then starts by itself when the app backgrounds. [onRestore] runs when the user taps the window's
     * restore button. [log] reaches homebase.log; NSLog does not.
     */
    fun start(remoteTrack: Any, inset: Boolean, insetMirrored: Boolean, onRestore: () -> Unit, log: (String) -> Unit): Any?
    fun stop()
}

/** Holds the PushKit token, or its invalidation (null), until Koin is up (App.init runs before initializeApp, which a pending crash report skips). */
class VoipTokenRelay {
    private class Report(val token: String?)

    private val lock = SynchronizedObject()
    private var last: Report? = null
    private var sink: ((String?) -> Unit)? = null

    fun onToken(token: String) = report(Report(token))

    fun onInvalidated() = report(Report(null))

    // One lock: PushKit reports on main, attach may run elsewhere, and a stale replay must not land after a newer report.
    private fun report(report: Report) {
        synchronized(lock) {
            last = report
            sink?.invoke(report.token)
        }
    }

    fun attach(sink: (String?) -> Unit) {
        synchronized(lock) {
            this.sink = sink
            last?.let { sink(it.token) }
        }
    }
}

/** What Swift and the call stack share; lives in this module only because Swift sees just the ComposeApp exports. */
object CallBridges {
    @kotlin.concurrent.Volatile
    var callKit: CallKitBridge? = null

    @kotlin.concurrent.Volatile
    var callKitActions: CallKitActions? = null

    @kotlin.concurrent.Volatile
    var pictureInPicture: CallPictureInPictureBridge? = null

    val voipToken = VoipTokenRelay()
}
