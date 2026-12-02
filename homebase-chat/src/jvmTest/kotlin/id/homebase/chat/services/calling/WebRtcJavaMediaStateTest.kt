package id.homebase.chat.services.calling

import dev.onvoid.webrtc.media.audio.HeadlessAudioDeviceModule
import dev.onvoid.webrtc.media.video.CustomVideoSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Real webrtc-java engines on UDP loopback: a camera turned off or a mic muted on one side reaches the other over the data channel. */
class WebRtcJavaMediaStateTest {
    private val frodo = "frodo.baggins.demo.rocks"
    private val sam = "samwise.gamgee.demo.rocks"

    private fun call(
        factory: CallEngineFactory,
        calleeFactory: CallEngineFactory = factory,
        block: suspend (caller: CallController, callee: CallController) -> Unit,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val net = LoopbackSignaling()
        val caller = CallController(frodo, net.endpoint(frodo), factory, scope)
        val callee = CallController(sam, net.endpoint(sam), calleeFactory, scope)
        try {
            caller.startCall(sam, video = true)
            withTimeout(15_000) { callee.state.first { it.phase == CallPhase.Incoming && it.pendingOfferSdp != null } }
            callee.accept()
            withTimeout(30_000) {
                caller.state.first { it.phase == CallPhase.Connected }
                callee.state.first { it.phase == CallPhase.Connected }
            }
            block(caller, callee)
        } finally {
            // Closed on a failure too: a test's native engines would otherwise run on into the next.
            runCatching { caller.hangup() }
            caller.close()
            callee.close()
            scope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test
    fun cameraOffAndMuteOnOneSideReachTheOther() {
        // The media state travels on the data channel, so a camera that sends no frames is enough.
        val cameras = CallEngineFactory { stun -> WebRtcJavaCallEngine(stun, HeadlessAudioDeviceModule(), cameraSource = { CustomVideoSource() }) }
        call(cameras) { caller, callee ->
            caller.setMuted(true)
            withTimeout(5_000) { callee.state.first { it.media.remoteMuted } }
            withTimeout(5_000) { callee.state.first { it.media.remoteVideo } }

            caller.setVideo(false)
            withTimeout(5_000) { callee.state.first { !it.media.remoteVideo } }

            caller.setVideo(true)
            withTimeout(5_000) { callee.state.first { it.media.remoteVideo } }
            assertEquals(CallPhase.Connected, callee.state.value.phase)
        }
    }

    // The host's own camera, where there is one: its native source stops and starts with the camera button.
    @Test
    fun aRealCameraTurnsOffAndOnWhereTheHostHasOne() {
        val synthetic = CallEngineFactory { stun -> WebRtcJavaCallEngine(stun, HeadlessAudioDeviceModule(), cameraSource = { CustomVideoSource() }) }
        val host = CallEngineFactory { stun -> WebRtcJavaCallEngine(stun, HeadlessAudioDeviceModule()) }
        call(host, calleeFactory = synthetic) { caller, callee ->
            if (caller.videos.value.local == null) return@call
            withTimeout(5_000) { callee.state.first { it.media.remoteVideo } }
            caller.setVideo(false)
            withTimeout(5_000) { callee.state.first { !it.media.remoteVideo } }
            caller.setVideo(true)
            withTimeout(5_000) { callee.state.first { it.media.remoteVideo } }
        }
    }

    @Test
    fun aCameraThatWontStartLeavesTheCallAudioOnly() {
        val refusing = CallEngineFactory { stun ->
            WebRtcJavaCallEngine(stun, HeadlessAudioDeviceModule(), cameraSource = { throw Error("Unhandled Exception") })
        }
        call(refusing) { caller, callee ->
            assertNull(caller.videos.value.local)
            assertNull(callee.videos.value.local)
            // The callee takes video as coming until the caller's media state says otherwise.
            withTimeout(5_000) { callee.state.first { !it.media.remoteVideo } }
            assertEquals(CallPhase.Connected, callee.state.value.phase)
        }
    }
}
