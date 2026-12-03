package id.homebase.chat.services.calling

import dev.onvoid.webrtc.media.DeviceChangeListener
import dev.onvoid.webrtc.media.video.CustomVideoSource
import id.homebase.api.client.calling.CallIceServer
import dev.onvoid.webrtc.RTCBundlePolicy
import dev.onvoid.webrtc.RTCRtcpMuxPolicy
import dev.onvoid.webrtc.media.audio.AudioDevice
import dev.onvoid.webrtc.media.audio.HeadlessAudioDeviceModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Real webrtc-java natives on real UDP loopback; also proves the natives load on this host. */
class WebRtcJavaCallEngineTest {
    private val frodo = "frodo.baggins.demo.rocks"
    private val sam = "samwise.gamgee.demo.rocks"

    // A blocking native call cannot be interrupted, so the body runs on a daemon thread that is abandoned on timeout; the test fails with its stack.
    private fun runWithin(timeoutMs: Long, body: () -> Unit) {
        var failure: Throwable? = null
        val worker = Thread({ try { body() } catch (e: Throwable) { failure = e } }, "native-test").apply { isDaemon = true }
        worker.start()
        worker.join(timeoutMs)
        if (worker.isAlive) throw AssertionError("test body still running after $timeoutMs ms:\n" + worker.stackTrace.joinToString("\n") { "  at $it" })
        failure?.let { throw it }
    }

    private fun nativeTest(body: suspend CoroutineScope.() -> Unit) = runWithin(180_000) { runBlocking(block = body) }

    private fun headless() = CallEngineFactory { stun -> WebRtcJavaCallEngine(stun, HeadlessAudioDeviceModule()) }

    private class FakeAudio(id: String) : AudioDevice(id, id)

    // Two of each, so a switch has somewhere to go without host sound hardware.
    private val fakeAudio = object : AudioDeviceList {
        val micList = listOf(FakeAudio("mic-a"), FakeAudio("mic-b"))
        val speakerList = listOf(FakeAudio("speaker-a"), FakeAudio("speaker-b"))
        override fun mics() = micList
        override fun speakers() = speakerList
        override fun defaultMic() = micList.first()
        override fun defaultSpeaker() = speakerList.first()
    }

    private fun withFakeAudio(stun: List<CallIceServer>) = WebRtcJavaCallEngine(stun, HeadlessAudioDeviceModule(), audioDevices = fakeAudio)

    @Test
    fun twoRealEnginesOverLoopbackSignalingReachConnectedAndFingerprintsMatch() = nativeTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val net = LoopbackSignaling()
            val caller = CallController(frodo, net.endpoint(frodo), headless(), scope)
            val callee = CallController(sam, net.endpoint(sam), headless(), scope)

            caller.startCall(sam, video = false)
            withTimeout(15_000) { callee.state.first { it.phase == CallPhase.Incoming && it.pendingOfferSdp != null } }
            callee.accept()

            withTimeout(30_000) {
                caller.state.first { it.phase == CallPhase.Connected }
                callee.state.first { it.phase == CallPhase.Connected }
            }
            val callerCode = withTimeout(5_000) { caller.state.first { it.verificationCode != null } }.verificationCode
            val calleeCode = withTimeout(5_000) { callee.state.first { it.verificationCode != null } }.verificationCode
            assertNotNull(callerCode)
            assertEquals(callerCode, calleeCode)

            caller.hangup()
            withTimeout(10_000) { callee.state.first { it.phase is CallPhase.Ended } }
            assertEquals(CallPhase.Ended(CallEndReason.Hangup(remote = true)), callee.state.value.phase)
            caller.close()
            callee.close()
        } finally {
            // Join so every controller teardown (engine.close, native dispose) finishes before the next test starts.
            scope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test
    fun thePeerConnectionRequiresMaxBundleAndRtcpMux() {
        val config = callRtcConfiguration(listOf(CallIceServer(urls = listOf("stun:stun.example.org:3478"))))

        assertEquals(RTCBundlePolicy.MAX_BUNDLE, config.bundlePolicy)
        assertEquals(RTCRtcpMuxPolicy.REQUIRE, config.rtcpMuxPolicy)
        assertEquals(listOf("stun:stun.example.org:3478"), config.iceServers.single().urls)
    }

    @Test
    fun aHostAudioDeviceThatFailsToInitializeFallsBackToTheHeadlessModuleAndSaysSo() = nativeTest {
        val engine = WebRtcJavaCallEngine(emptyList(), hostAudioDevice = { throw IllegalStateException("no sound hardware") })
        try {
            val first = withTimeout(5_000) { engine.events.first() }
            assertEquals(MediaEvent.AudioUnavailable, first)
            assertEquals(3, engine.createOffer(video = false).lines().count { it.startsWith("m=") })
        } finally {
            engine.closeBlocking()
        }
    }

    @Test
    fun anOfferWithAudioVideoAndDataGathersCandidatesOnTheFirstMediaSectionOnly() = nativeTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = WebRtcJavaCallEngine(emptyList(), HeadlessAudioDeviceModule())
        try {
            val ice = Channel<MediaEvent.LocalIce>(Channel.UNLIMITED)
            scope.launch(start = CoroutineStart.UNDISPATCHED) { engine.events.collect { if (it is MediaEvent.LocalIce) ice.trySend(it) } }

            val offer = engine.createOffer(video = false)
            assertEquals(3, offer.lines().count { it.startsWith("m=") }, offer)
            val gathered = buildList {
                add(withTimeout(10_000) { ice.receive() })
                while (true) add(withTimeoutOrNull(2_000) { ice.receive() } ?: break)
            }

            assertEquals(setOf(0), gathered.map { it.sdpMLineIndex }.toSet(), gathered.joinToString("\n"))
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            engine.closeBlocking()
        }
    }

    @Test
    fun engineReportsConnectedAndSurvivesAnIceRestart() = nativeTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val a = WebRtcJavaCallEngine(emptyList(), HeadlessAudioDeviceModule())
        val b = WebRtcJavaCallEngine(emptyList(), HeadlessAudioDeviceModule())
        try {
            val iceA = Channel<MediaEvent.LocalIce>(Channel.UNLIMITED)
            val iceB = Channel<MediaEvent.LocalIce>(Channel.UNLIMITED)
            val connectedA = CompletableDeferred<Unit>()
            val connectedB = CompletableDeferred<Unit>()
            fun watch(e: WebRtcJavaCallEngine, ice: Channel<MediaEvent.LocalIce>, connected: CompletableDeferred<Unit>) =
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    e.events.collect {
                        if (it is MediaEvent.LocalIce) ice.trySend(it)
                        if (it == MediaEvent.Connected) connected.complete(Unit)
                    }
                }
            watch(a, iceA, connectedA)
            watch(b, iceB, connectedB)

            val offer = a.createOffer(video = false)
            assertTrue(offer.startsWith("v=0"))
            val answer = b.answer(offer, video = false)
            a.applyRemote(answer)
            scope.launch { for (c in iceA) b.addIce(c.candidate, c.sdpMid, c.sdpMLineIndex) }
            scope.launch { for (c in iceB) a.addIce(c.candidate, c.sdpMid, c.sdpMLineIndex) }
            withTimeout(30_000) { connectedA.await(); connectedB.await() }

            val restart = a.restartIce()
            assertTrue(restart.contains("a=ice-ufrag"))
            a.applyRemote(b.answerRestart(restart))
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
            a.closeBlocking()
            b.closeBlocking()
            // A candidate that lands after close() must be dropped, not hit a disposed native connection.
            a.addIce("candidate:1 1 udp 2122260223 127.0.0.1 50000 typ host", "0", 0)
            a.closeBlocking()
        }
    }

    @Test
    fun newIceServersAreTakenRefusedWithoutALoginAndIgnoredOnceClosed() = nativeTest {
        val engine = WebRtcJavaCallEngine(emptyList(), HeadlessAudioDeviceModule())
        val turn = listOf("turn:turn.invalid:3479?transport=udp")
        assertTrue(engine.setIceServers(listOf(CallIceServer(listOf("stun:stun.invalid:3478")), CallIceServer(turn, "user", "secret"))))
        assertFalse(engine.setIceServers(listOf(CallIceServer(turn))))
        engine.closeBlocking()
        assertFalse(engine.setIceServers(listOf(CallIceServer(turn, "user", "secret"))))
    }

    @Test
    fun deviceListIsReportedGracefullyAndCloseUnregistersTheListenerTwiceOver() = nativeTest {
        val engine = withFakeAudio(emptyList())
        val devices = engine.mediaDevices.devices.value
        assertEquals(listOf("mic-a", "mic-b", "speaker-a", "speaker-b"), devices.filter { it.kind != MediaDeviceKind.Camera }.map { it.id })
        val selected = engine.mediaDevices.selected.value
        MediaDeviceKind.entries.forEach { kind ->
            val ofKind = devices.filter { it.kind == kind }
            if (ofKind.isEmpty()) assertEquals(null, selected[kind]) else assertTrue(ofKind.any { it.id == selected[kind] }, "$kind has a selection")
        }
        engine.closeBlocking()
        engine.closeBlocking()
    }

    @Test
    fun aSuppliedAudioModuleWithoutVideoNeverAsksTheHostForDevices() = nativeTest {
        val engine = WebRtcJavaCallEngine(emptyList(), HeadlessAudioDeviceModule(), renderVideo = false)
        assertEquals(emptyList(), engine.mediaDevices.devices.value)
        assertFalse(engine.followsDeviceChanges)
        engine.closeBlocking()
    }

    @Test
    fun aSuppliedCameraAndAudioModuleFollowNoDeviceChanges() = nativeTest {
        val engine = WebRtcJavaCallEngine(emptyList(), HeadlessAudioDeviceModule(), cameraSource = { CustomVideoSource() })
        assertFalse(engine.followsDeviceChanges)
        engine.closeBlocking()
    }

    @Test
    fun enginesFollowOneProcessWideHotPlugListenerAndCloseWithoutDetaching() = nativeTest {
        var attaches = 0
        val fanOut = DeviceChangeFanOut { attaches++ }
        val first = WebRtcJavaCallEngine(emptyList(), HeadlessAudioDeviceModule(), deviceChangeFanOut = fanOut)
        val second = WebRtcJavaCallEngine(emptyList(), HeadlessAudioDeviceModule(), deviceChangeFanOut = fanOut)
        assertEquals(1, attaches)
        assertEquals(2, fanOut.followerCount)
        runWithin(3_000) { first.closeBlocking() }
        assertEquals(1, fanOut.followerCount)
        runWithin(3_000) { second.closeBlocking() }
        assertEquals(0, fanOut.followerCount)
    }

    @Test
    fun aDeviceChangeMakesAnEngineReadItsDevicesAgainAndNothingOnceAllAreClosed() = nativeTest {
        var listener: DeviceChangeListener? = null
        val fanOut = DeviceChangeFanOut { listener = it }
        var reads = 0
        val counting = object : AudioDeviceList {
            override fun mics(): List<AudioDevice> = fakeAudio.mics().also { reads++ }
            override fun speakers() = fakeAudio.speakers()
            override fun defaultMic() = fakeAudio.defaultMic()
            override fun defaultSpeaker() = fakeAudio.defaultSpeaker()
        }
        val engine = WebRtcJavaCallEngine(emptyList(), HeadlessAudioDeviceModule(), audioDevices = counting, deviceChangeFanOut = fanOut)
        val before = reads
        listener!!.deviceConnected(null)
        runWithin(3_000) { while (reads == before) Thread.sleep(10) }
        engine.closeBlocking()
        // After the last call the monitor stays attached; a change then reaches no one.
        val afterClose = reads
        listener!!.deviceDisconnected(null)
        Thread.sleep(100)
        assertEquals(afterClose, reads)
    }

    @Test
    fun aNativeCallThatNeverReturnsFailsTheTestInsteadOfBlockingGradle() {
        val failure = assertFailsWith<AssertionError> { runWithin(200) { Thread.sleep(Long.MAX_VALUE) } }
        assertTrue("still running after 200 ms" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun aFailedSwitchWithNoDefaultDeviceResumesAudioOnTheCurrentDevice() = nativeTest {
        val engine = withFakeAudio(emptyList())
        try {
            var resumed = false
            assertFailsWith<IllegalStateException> {
                engine.switchAudio(FakeAudio("missing"), previous = null, remember = {}, resume = { resumed = true }) { error("refused") }
            }
            assertTrue(resumed, "audio restarted on the current device")
        } finally {
            engine.close()
        }
    }

    @Test
    fun switchingMicAndSpeakerOnAConnectedCallKeepsItConnectedWithTheTrackEnabled() = nativeTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engines = mutableListOf<WebRtcJavaCallEngine>()
        val factory = CallEngineFactory { stun -> withFakeAudio(stun).also { engines += it } }
        try {
            val net = LoopbackSignaling()
            val caller = CallController(frodo, net.endpoint(frodo), factory, scope)
            val callee = CallController(sam, net.endpoint(sam), headless(), scope)
            caller.startCall(sam, video = false)
            withTimeout(15_000) { callee.state.first { it.phase == CallPhase.Incoming && it.pendingOfferSdp != null } }
            callee.accept()
            withTimeout(30_000) { caller.state.first { it.phase == CallPhase.Connected } }

            val devices = withTimeout(5_000) { caller.mediaDevices.first { it != null } }!!
            val offersBefore = net.sent.count { it.signal is CallSignal.Offer }
            for (kind in listOf(MediaDeviceKind.Mic, MediaDeviceKind.Speaker)) {
                val other = devices.devices.value.first { it.kind == kind && it.id != devices.selected.value[kind] }
                // The headless module has one device of each, so this proves the switch path runs, not that audio moved.
                devices.select(kind, other.id)
                assertEquals(other.id, devices.selected.value[kind], "$kind switched")
                assertEquals(CallPhase.Connected, caller.state.value.phase)
            }
            assertTrue(engines.single().isAudioEnabled())
            assertEquals(offersBefore, net.sent.count { it.signal is CallSignal.Offer }, "device switches never renegotiate")

            caller.hangup()
            caller.close()
            callee.close()
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    @Test
    fun switchingCameraOnAVideoCallSwapsTheSourceWithoutANewOffer() = nativeTest {
        val cameras = runCatching { dev.onvoid.webrtc.media.MediaDevices.getVideoCaptureDevices() }.getOrDefault(emptyList())
        if (cameras.size < 2) return@nativeTest
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val net = LoopbackSignaling()
            val caller = CallController(frodo, net.endpoint(frodo), headless(), scope)
            val callee = CallController(sam, net.endpoint(sam), headless(), scope)
            caller.startCall(sam, video = true)
            withTimeout(15_000) { callee.state.first { it.phase == CallPhase.Incoming && it.pendingOfferSdp != null } }
            callee.accept()
            withTimeout(30_000) { caller.state.first { it.phase == CallPhase.Connected } }

            val devices = withTimeout(5_000) { caller.mediaDevices.first { it != null } }!!
            val current = devices.selected.value[MediaDeviceKind.Camera]
            val other = devices.devices.value.first { it.kind == MediaDeviceKind.Camera && it.id != current }
            val offersBefore = net.sent.count { it.signal is CallSignal.Offer }
            devices.select(MediaDeviceKind.Camera, other.id)
            assertEquals(CallPhase.Connected, caller.state.value.phase)
            assertEquals(offersBefore, net.sent.count { it.signal is CallSignal.Offer })
            caller.hangup()
            caller.close()
            callee.close()
        } finally {
            scope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }
}
