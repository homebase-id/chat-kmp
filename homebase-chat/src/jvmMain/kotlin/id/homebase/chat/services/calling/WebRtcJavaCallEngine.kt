package id.homebase.chat.services.calling

import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.Channel
import co.touchlab.kermit.Logger
import dev.onvoid.webrtc.CreateSessionDescriptionObserver
import dev.onvoid.webrtc.PeerConnectionFactory
import dev.onvoid.webrtc.RTCAnswerOptions
import dev.onvoid.webrtc.RTCBundlePolicy
import dev.onvoid.webrtc.RTCConfiguration
import id.homebase.api.client.calling.CallIceServer
import dev.onvoid.webrtc.RTCDataChannel
import dev.onvoid.webrtc.RTCDataChannelBuffer
import dev.onvoid.webrtc.RTCDataChannelInit
import dev.onvoid.webrtc.RTCDataChannelObserver
import dev.onvoid.webrtc.RTCDataChannelState
import dev.onvoid.webrtc.RTCIceCandidate
import dev.onvoid.webrtc.RTCIceServer
import dev.onvoid.webrtc.RTCOfferOptions
import dev.onvoid.webrtc.RTCPeerConnection
import dev.onvoid.webrtc.RTCRtcpMuxPolicy
import dev.onvoid.webrtc.RTCRtpSender
import dev.onvoid.webrtc.RTCRtpTransceiver
import dev.onvoid.webrtc.RTCRtpTransceiverDirection
import dev.onvoid.webrtc.RTCRtpTransceiverInit
import dev.onvoid.webrtc.RTCSdpType
import dev.onvoid.webrtc.RTCSessionDescription
import dev.onvoid.webrtc.logging.LogSink
import dev.onvoid.webrtc.logging.Logging
import dev.onvoid.webrtc.media.Device
import dev.onvoid.webrtc.media.DeviceChangeListener
import dev.onvoid.webrtc.media.MediaDevices
import dev.onvoid.webrtc.media.MediaStreamTrack
import dev.onvoid.webrtc.media.audio.AudioDevice
import dev.onvoid.webrtc.media.audio.AudioDeviceModule
import dev.onvoid.webrtc.media.audio.AudioDeviceModuleBase
import dev.onvoid.webrtc.media.audio.HeadlessAudioDeviceModule
import dev.onvoid.webrtc.media.audio.AudioOptions
import dev.onvoid.webrtc.media.audio.AudioTrack
import dev.onvoid.webrtc.media.audio.AudioTrackSink
import dev.onvoid.webrtc.media.audio.AudioTrackSource
import dev.onvoid.webrtc.media.video.CustomVideoSource
import dev.onvoid.webrtc.media.video.VideoCaptureCapability
import dev.onvoid.webrtc.media.video.VideoDevice
import dev.onvoid.webrtc.media.video.VideoDeviceSource
import dev.onvoid.webrtc.media.video.VideoTrack
import dev.onvoid.webrtc.media.video.VideoTrackSource
import java.nio.ByteBuffer
import java.util.Timer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.concurrent.timerTask
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import id.homebase.api.coroutines.ioDispatcher

/** The mics and speakers to offer; each descriptor must be one the engine's audio module can select. */
interface AudioDeviceList {
    fun mics(): List<AudioDevice>
    fun speakers(): List<AudioDevice>
    fun defaultMic(): AudioDevice?
    fun defaultSpeaker(): AudioDevice?
}

internal object HostAudioDevices : AudioDeviceList {
    override fun mics(): List<AudioDevice> = MediaDevices.getAudioCaptureDevices()
    override fun speakers(): List<AudioDevice> = MediaDevices.getAudioRenderDevices()
    override fun defaultMic(): AudioDevice? = MediaDevices.getDefaultAudioCaptureDevice()
    override fun defaultSpeaker(): AudioDevice? = MediaDevices.getDefaultAudioRenderDevice()
}

/**
 * Desktop engine over webrtc-java. A supplied [audioDevice] (e.g. a headless module) defaults to no [audioDevices],
 * since asking the host for them can block forever without sound hardware; with [renderVideo] false as well, no
 * hot-plug listener is registered, nor with a [cameraSource], which replaces the camera as the video source.
 */
class WebRtcJavaCallEngine(
    iceServers: List<CallIceServer>,
    audioDevice: AudioDeviceModuleBase? = null,
    devicePreferences: CallDevicePreferences = InMemoryCallDevicePreferences(),
    private val cameraSource: (() -> VideoTrackSource)? = null,
    private val audioSource: (() -> AudioTrackSource)? = null,
    private val remoteAudioSink: AudioTrackSink? = null,
    private val renderVideo: Boolean = true,
    private val ownsAudioDevice: Boolean = audioDevice == null,
    private val audioDevices: AudioDeviceList? = if (audioDevice == null) HostAudioDevices else null,
    hostAudioDevice: () -> AudioDeviceModuleBase = { AudioDeviceModule() },
) : CallEngine {
    private val _events = Channel<MediaEvent>(Channel.UNLIMITED)
    override val events: Flow<MediaEvent> = _events.receiveAsFlow()

    private val _local = MutableStateFlow<VideoHandle?>(null)
    private val _remote = MutableStateFlow<VideoHandle?>(null)
    override val localVideo: StateFlow<VideoHandle?> = _local.asStateFlow()
    override val remoteVideo: StateFlow<VideoHandle?> = _remote.asStateFlow()

    private val buildSteps = mutableListOf<String>()

    private inline fun <T> timed(step: String, block: () -> T): T {
        val started = TimeSource.Monotonic.markNow()
        return block().also { buildSteps += "$step ${started.elapsedNow().inWholeMilliseconds}ms" }
    }

    init {
        timed("native logs") { nativeLogs }
    }

    private var headlessFallback = false
    private val adm: AudioDeviceModuleBase = timed("audio device") {
        audioDevice ?: try {
            hostAudioDevice()
        } catch (e: Exception) {
            Logger.w(e, "WebRtcJava") { "host AudioDeviceModule failed to initialize; falling back to the headless module, the call has no sound" }
            headlessFallback = true
            _events.trySend(MediaEvent.AudioUnavailable)
            HeadlessAudioDeviceModule()
        }
    }
    private val hostDevices = if (headlessFallback) null else audioDevices
    private val factory = timed("factory") { PeerConnectionFactory(adm) }
    @Volatile private var audioTrack: AudioTrack? = null
    private var videoTrack: VideoTrack? = null
    private var videoSender: RTCRtpSender? = null
    private val sendLadder = SendResolutionLadder { scale -> videoSender?.let { scaleVideoSender(it, scale) } }
    private var videoSource: VideoDeviceSource? = null
    private val capturedFrames = FrameCounter()
    private val cameraWatch = Timer("call-camera-watch", true)
    private var localFrames: JvmVideoHandle? = null
    private var remoteFrames: JvmVideoHandle? = null
    private var remoteTrack: VideoTrack? = null
    private var remoteAudio: AudioTrack? = null
    private val mapper = PeerEventMapper { _events.trySend(it) }
    private val mediaState = MediaStateLink("WebRtcJava") { _events.trySend(it) }
    private var stateChannel: RTCDataChannel? = null

    // Channel calls block on the signaling thread, so it never takes this lock: the open callback hands off to the timer.
    private val stateLock = Any()
    @Volatile private var cameraOn = true
    private var cameraTried = emptyList<String>()

    // Native callbacks arrive on WebRTC threads; the lock keeps close() from disposing the connection under a live call.
    internal val lock = Any()

    // Held by the signaling thread in onTrack, so never across a peer call: getStats and addIceCandidate block on that thread.
    private val remoteLock = Any()
    @Volatile private var closed = false

    // deviceLock serialises picker work and is always taken before [lock]; close() never takes it.
    private val deviceLock = Any()
    private val nativeDevices = mutableMapOf<Pair<MediaDeviceKind, String>, Device>()

    // getSignalLevel waits on the signaling thread, so the meter runs under its own lock, never [lock].
    private val levelLock = Any()
    private var levelStopped = false
    @Volatile private var live = false
    @Volatile private var micMuted = false

    private val deviceExecutor = Executors.newSingleThreadExecutor { task -> Thread(task, "call-devices").apply { isDaemon = true } }
    internal val listenerRegistered = AtomicBoolean(false)
    internal var unregisterDeviceListener: (DeviceChangeListener) -> Unit = MediaDevices::removeDeviceChangeListener
    private val refreshQueued = AtomicBoolean(false)
    private val deviceListener = object : DeviceChangeListener {
        override fun deviceConnected(device: Device) = guardNative("deviceConnected", {}) { refreshDevices() }
        override fun deviceDisconnected(device: Device) = guardNative("deviceDisconnected", {}) { refreshDevices() }
    }

    private val devices = ManagedCallMediaDevices(
        enumerate = ::enumerateDevices,
        apply = ::applyDevice,
        preferences = devicePreferences,
        serialize = { step -> synchronized(deviceLock) { step() } },
        onApplyFailed = { device, e -> Logger.w(e, "WebRtcJava") { "could not switch ${device.kind} to ${device.name}" } },
    )
    override val mediaDevices: CallMediaDevices get() = devices

    private val peer: RTCPeerConnection = timed("peer connection") {
        factory.createPeerConnection(
            callRtcConfiguration(iceServers),
            GuardedPeerObserver(
                mapper = mapper,
                isClosed = { closed },
                setLive = { live = it },
                track = ::handleTrack,
                onError = ::failCall,
            ),
        ) ?: error("webrtc-java returned no peer connection")
    }

    // Declared before statsTimer: the init below can outlast STATS_PERIOD_MS, and the first tick reads it.
    @Volatile
    private var previousStats = emptyList<StatsEntry>()

    private val statsTimer = Timer("call-stats", true).apply {
        schedule(timerTask { logVideoStats() }, STATS_PERIOD_MS, STATS_PERIOD_MS)
    }

    private val micLevelTimer = Timer("call-mic-level", true).apply {
        schedule(timerTask { pollMicLevel() }, MIC_LEVEL_PERIOD_MS, MIC_LEVEL_PERIOD_MS)
    }

    private val mediaStateTimer = Timer("call-media-state", true).apply {
        schedule(timerTask { mediaState.resend() }, MEDIA_STATE_RESEND_MS, MEDIA_STATE_RESEND_MS)
    }

    init {
        timed("devices") { devices.refresh() }
        // Hot-plug needs the platform device monitor (PulseAudio on Linux, which webrtc-java reports as java.lang.Error); without it the call still runs on the devices enumerated above.
        if (!closed && (hostDevices != null || (renderVideo && cameraSource == null))) {
            timed("hot-plug") { runCatching { MediaDevices.addDeviceChangeListener(deviceListener) } }
                .onSuccess { listenerRegistered.set(true) }
                .onFailure { Logger.w(it, "WebRtcJava") { "device hot-plug unavailable, the pickers will not follow device changes" } }
        }
        Logger.i(tag = "WebRtcJava") { "engine built: ${buildSteps.joinToString()}" }
    }

    // A hot-plug fires a burst of callbacks; one enumeration covers them all.
    private fun refreshDevices() {
        if (closed || !refreshQueued.compareAndSet(false, true)) return
        runCatching {
            deviceExecutor.execute {
                refreshQueued.set(false)
                if (!closed) devices.refresh()
            }
        }.onFailure { refreshQueued.set(false) }
    }

    private fun pollMicLevel() {
        val level = synchronized(levelLock) {
            if (levelStopped) return
            val track = audioTrack
            if (!live || micMuted || track == null) 0f else normalizeMicLevel(track.signalLevel)
        }
        devices.setMicLevel(level)
    }

    private fun enumerateDevices(): List<MediaDevice> {
        nativeDevices.clear()
        val found = mutableListOf<MediaDevice>()
        fun add(kind: MediaDeviceKind, list: List<Device>, defaultId: String?) = list.forEach { device ->
            nativeDevices[kind to device.descriptor] = device
            found += MediaDevice(device.descriptor, device.name, kind, isDefault = device.descriptor == defaultId)
        }
        hostDevices?.let { audio ->
            runCatching {
                add(MediaDeviceKind.Mic, audio.mics(), runCatching { audio.defaultMic()?.descriptor }.getOrNull())
            }
            runCatching {
                add(MediaDeviceKind.Speaker, audio.speakers(), runCatching { audio.defaultSpeaker()?.descriptor }.getOrNull())
            }
        }
        if (renderVideo && cameraSource == null) runCatching { add(MediaDeviceKind.Camera, cameras(), null) }
        return found
    }

    private fun applyDevice(device: MediaDevice) {
        val asked = System.nanoTime()
        Logger.i(tag = "WebRtcJava") { "switch ${device.kind} to ${device.name} requested" }
        var locked = asked
        try {
            synchronized(lock) {
                locked = System.nanoTime()
                applyDeviceLocked(device)
            }
        } finally {
            val now = System.nanoTime()
            Logger.i(tag = "WebRtcJava") { "switch ${device.kind} to ${device.name} returned: lockWait=${(locked - asked) / 1_000_000}ms native=${(now - locked) / 1_000_000}ms" }
        }
    }

    private fun applyDeviceLocked(device: MediaDevice) {
        if (closed) return
        val native = nativeDevices[device.kind to device.id] ?: error("${device.name} is no longer present")
        // Before the first pick the call is still on the system default, so that is what a failed switch restores.
        when (device.kind) {
            MediaDeviceKind.Mic -> switchAudio(native as AudioDevice, activeMic ?: runCatching { hostDevices?.defaultMic() }.getOrNull(), { activeMic = it }, resume = { adm.initRecording(); adm.startRecording() }) {
                adm.stopRecording(); adm.setRecordingDevice(it); adm.initRecording(); adm.startRecording()
            }
            MediaDeviceKind.Speaker -> switchAudio(native as AudioDevice, activeSpeaker ?: runCatching { hostDevices?.defaultSpeaker() }.getOrNull(), { activeSpeaker = it }, resume = { adm.initPlayout(); adm.startPlayout() }) {
                adm.stopPlayout(); adm.setPlayoutDevice(it); adm.initPlayout(); adm.startPlayout()
            }
            MediaDeviceKind.Camera -> switchCaptureDevice(native as VideoDevice)
        }
    }

    private var activeMic: AudioDevice? = null
    private var activeSpeaker: AudioDevice? = null

    // With no known previous device (no system default either), [resume] restarts audio on whatever the module still has selected.
    internal fun switchAudio(target: AudioDevice, previous: AudioDevice?, remember: (AudioDevice) -> Unit, resume: () -> Unit, start: (AudioDevice) -> Unit) {
        startNative(target.name, onFailure = {
            if (previous != null) {
                runCatching { start(previous) }
            } else {
                Logger.w(tag = "WebRtcJava") { "${target.name} failed and there is no default device; keeping the current device active" }
                runCatching { resume() }
            }
        }) { start(target) }
        remember(target)
    }

    private fun switchCaptureDevice(device: VideoDevice, tried: List<String> = listOf(device.descriptor), fallback: Boolean = false) {
        val source = videoSource ?: return
        source.stop()
        source.setVideoCaptureDevice(device)
        captureCapability(device)?.let { source.setVideoCaptureCapability(it) }
        localFrames?.mirrored = cameraMirrored(device.name, device.deviceTransport?.name)
        cameraTried = tried
        if (!cameraOn) return
        source.start()
        watchForSilentCamera(tried)
        if (fallback) devices.markApplied(MediaDeviceKind.Camera, device.descriptor)
    }

    private fun captureCapability(device: VideoDevice): VideoCaptureCapability? =
        runCatching { pickCapability(MediaDevices.getVideoCaptureCapabilities(device).map { Capability(it.width, it.height, it.frameRate) }) }
            .getOrNull()?.let { VideoCaptureCapability(it.width, it.height, it.frameRate) }

    // A device that opens but never delivers (a virtual camera whose app is closed) is replaced by the next one.
    private fun watchForSilentCamera(tried: List<String>) {
        val seen = capturedFrames.count.get()
        cameraWatch.schedule(timerTask {
            synchronized(lock) {
                if (closed || !cameraOn || capturedFrames.count.get() != seen) return@synchronized
                val available = cameras()
                val next = nextCameraAfterSilence(available.map { it.descriptor }, tried)
                    ?: return@synchronized Logger.w(tag = "WebRtcJava") { "camera delivered no frames and no other camera is left" }
                val device = available.first { it.descriptor == next }
                Logger.w(tag = "WebRtcJava") { "camera delivered no frames in ${CAMERA_SILENCE_MS}ms, switching to ${device.name}" }
                runCatching { switchCaptureDevice(device, tried + next, fallback = true) }
                    .onFailure { Logger.w(it, "WebRtcJava") { "fallback camera ${device.name} failed" } }
            }
        }, CAMERA_SILENCE_MS)
    }

    private fun logVideoStats() {
        synchronized(lock) {
            if (closed) return
            peer.getStats { report ->
                val entries = report.stats.values.map { StatsEntry(it.type.name.lowercase().replace('_', '-'), it.attributes, it.id) }
                videoStatsLines(entries, localTrack = videoTrack?.let { if (it.isEnabled) "enabled" else "disabled" }, previous = previousStats)
                    .forEach { line -> Logger.i(tag = "WebRtcJava") { line } }
                if (!closed) sendLadder.onStats(entries)?.let { line -> Logger.i(tag = "WebRtcJava") { line } }
                previousStats = entries
            }
        }
    }

    private fun failCall(t: Throwable) {
        if (!closed) _events.trySend(MediaEvent.Failed(FailReason.Other))
    }

    private fun handleTrack(transceiver: RTCRtpTransceiver) {
        val received = transceiver.receiver.track
        if (received is AudioTrack) {
            val sink = remoteAudioSink ?: return
            synchronized(remoteLock) {
                if (closed) return
                received.addSink(sink)
                remoteAudio = received
            }
            return
        }
        if (!renderVideo) return
        val track = received as? VideoTrack ?: return
        synchronized(remoteLock) {
            if (closed) return
            val handle = JvmVideoHandle().also { remoteFrames = it }
            track.addSink(handle.sink)
            remoteTrack = track
            _remote.value = handle
        }
    }

    internal fun isAudioEnabled(): Boolean = audioTrack?.isEnabled == true

    private fun checkOpen() {
        if (closed) throw CallEngineException(FailReason.Other, "engine closed")
    }

    private fun addLocalMedia(video: Boolean, offering: Boolean) = synchronized(lock) {
        checkOpen()
        if (audioTrack == null) {
            val source = audioSource?.invoke() ?: factory.createAudioSource(AudioOptions().apply {
                echoCancellation = true
                autoGainControl = true
                noiseSuppression = true
            })
            audioTrack = factory.createAudioTrack("audio0", source).also { peer.addTrack(it, listOf(STREAM_ID)) }
        }
        if (video && renderVideo && videoTrack == null) startCamera()
        if (offering && videoSender == null) addIdleVideoTransceiver()
        mediaState.setCamera(videoTrack != null && cameraOn)
        if (stateChannel == null) openStateChannel()
    }

    // Created after the tracks so the audio and video m-lines keep their indexes; an older peer never opens it.
    private fun openStateChannel() {
        val init = RTCDataChannelInit().apply {
            negotiated = true
            id = MEDIA_STATE_CHANNEL_ID
            ordered = true
        }
        val channel = peer.createDataChannel(MEDIA_STATE_CHANNEL_LABEL, init) ?: return
        synchronized(stateLock) { stateChannel = channel }
        channel.registerObserver(object : RTCDataChannelObserver {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit

            override fun onStateChange() = guardNative("onStateChange", {}) {
                when (channel.state) {
                    RTCDataChannelState.OPEN -> mediaStateTimer.schedule(timerTask { mediaState.opened(::sendState) }, 0)
                    RTCDataChannelState.CLOSING, RTCDataChannelState.CLOSED -> mediaState.closed()
                    else -> Unit
                }
            }

            override fun onMessage(buffer: RTCDataChannelBuffer) = guardNative("onMessage", {}) {
                val bytes = ByteArray(buffer.data.remaining()).also { buffer.data.get(it) }
                mediaState.received(bytes)
            }
        })
    }

    private fun sendState(bytes: ByteArray): Boolean = synchronized(stateLock) {
        val channel = stateChannel ?: return false
        try {
            channel.send(RTCDataChannelBuffer(ByteBuffer.wrap(bytes), true))
            true
        } catch (e: Exception) {
            Logger.w(e, "WebRtcJava") { "media-state send failed" }
            false
        }
    }

    private fun startCamera() {
        try {
            val (source, mirrored) = cameraSource?.let { startNative("camera") { it() } to false } ?: openDeviceCamera() ?: return
            val track = factory.createVideoTrack("video0", source)
            val handle = JvmVideoHandle(mirrored).also { localFrames = it }
            track.addSink(handle.sink)
            track.addSink(capturedFrames)
            val sender = videoSender?.also { it.replaceTrack(track) } ?: peer.addTrack(track, listOf(STREAM_ID))
            videoSender = sender.also(::configureVideoSender)
            videoTrack = track
            _local.value = handle
            if (videoSource != null) watchForSilentCamera(cameraTried)
        } catch (e: Exception) {
            Logger.w(e, "WebRtcJava") { "camera unavailable, continuing audio-only" }
            // A camera that started before a later step failed would keep running, its light on, with no track.
            videoSource?.let { runCatching { it.stop() }; runCatching { it.dispose() } }
            videoSource = null
        }
    }

    private fun openDeviceCamera(): Pair<VideoTrackSource, Boolean>? {
        val available = cameras()
        val chosen = devices.selected.value[MediaDeviceKind.Camera]
        val device = available.firstOrNull { it.descriptor == chosen } ?: available.firstOrNull() ?: run {
            Logger.w(tag = "WebRtcJava") { "no camera found, continuing audio-only" }
            return null
        }
        Logger.i(tag = "WebRtcJava") { "camera ${device.name} of ${available.map { it.name }}" }
        val source = VideoDeviceSource()
        startNative("camera ${device.name}", onFailure = { runCatching { source.dispose() } }) {
            source.setVideoCaptureDevice(device)
            captureCapability(device)?.let { source.setVideoCaptureCapability(it) }
            source.start()
        }
        videoSource = source
        cameraTried = listOf(device.descriptor)
        // A webcam faces the user, so its preview is mirrored; the transmitted frames are untouched.
        return source to cameraMirrored(device.name, device.deviceTransport?.name)
    }

    // A send-receive video transceiver with no track lets either side start a camera later without renegotiating.
    // webrtc-java refuses a transceiver without a track, so a placeholder goes on and comes straight off again.
    private fun addIdleVideoTransceiver() {
        val source = CustomVideoSource()
        val placeholder = factory.createVideoTrack("video-idle", source)
        try {
            val init = RTCRtpTransceiverInit().apply {
                direction = RTCRtpTransceiverDirection.SEND_RECV
                streamIds = listOf(STREAM_ID)
            }
            videoSender = peer.addTransceiver(placeholder, init).sender.also { it.replaceTrack(null) }
        } finally {
            placeholder.dispose()
            source.dispose()
        }
    }

    private fun adoptOfferedVideo() {
        synchronized(lock) {
            if (closed || videoSender != null) return
            val transceiver = peer.transceivers.firstOrNull { it.receiver.track?.kind == MediaStreamTrack.VIDEO_TRACK_KIND } ?: return
            transceiver.direction = RTCRtpTransceiverDirection.SEND_RECV
            videoSender = transceiver.sender
        }
    }

    override suspend fun createOffer(video: Boolean): String {
        devices.applyPreferences()
        addLocalMedia(video, offering = true)
        return offer(RTCOfferOptions())
    }

    override suspend fun answer(offerSdp: String, video: Boolean): String {
        devices.applyPreferences()
        addLocalMedia(video, offering = false)
        setRemote(RTCSessionDescription(RTCSdpType.OFFER, offerSdp))
        adoptOfferedVideo()
        return createAnswer()
    }

    override suspend fun applyRemote(answerSdp: String) = setRemote(RTCSessionDescription(RTCSdpType.ANSWER, answerSdp))

    // webrtc-java throws where webrtc-kmp returns false.
    override fun setIceServers(iceServers: List<CallIceServer>): Boolean = synchronized(lock) {
        if (closed) return false
        try {
            peer.setConfiguration(peer.configuration.apply { this.iceServers = iceServers.map { it.toRtc() } })
            true
        } catch (e: RuntimeException) {
            Logger.w(tag = "WebRtcJava") { "ICE servers refused: ${e.message}" }
            false
        }
    }

    override suspend fun restartIce(): String = offer(RTCOfferOptions().apply { iceRestart = true })

    override suspend fun answerRestart(offerSdp: String): String {
        setRemote(RTCSessionDescription(RTCSdpType.OFFER, offerSdp))
        return createAnswer()
    }

    override suspend fun addIce(candidate: String, sdpMid: String?, sdpMLineIndex: Int?) {
        synchronized(lock) {
            if (closed) return
            peer.addIceCandidate(RTCIceCandidate(sdpMid ?: "", sdpMLineIndex ?: 0, candidate))
        }
    }

    private suspend fun offer(options: RTCOfferOptions) = createLocal { peer.createOffer(options, it) }

    private suspend fun createAnswer() = createLocal { peer.createAnswer(RTCAnswerOptions(), it) }

    private suspend fun createLocal(create: (CreateSessionDescriptionObserver) -> Unit): String {
        checkOpen()
        val description = suspendCancellableCoroutine { cont ->
            create(GuardedCreateObserver(cont, ::failCall))
        }
        setLocal(description)
        return description.sdp
    }

    private suspend fun setLocal(description: RTCSessionDescription) = suspendCancellableCoroutine { cont ->
        checkOpen()
        peer.setLocalDescription(description, GuardedSetObserver(cont, ::failCall))
    }

    private suspend fun setRemote(description: RTCSessionDescription) = suspendCancellableCoroutine { cont ->
        checkOpen()
        peer.setRemoteDescription(description, GuardedSetObserver(cont, ::failCall))
    }

    override fun setMuted(muted: Boolean) {
        micMuted = muted
        synchronized(lock) { if (!closed) audioTrack?.isEnabled = !muted }
        mediaState.setMic(!muted)
    }

    // The source stops too, so the camera light goes off and the peer is told instead of receiving black frames.
    override fun setVideo(on: Boolean) {
        synchronized(lock) {
            if (closed) return
            val track = videoTrack ?: return
            cameraOn = on
            track.isEnabled = on
            if (on) {
                videoSource?.start()
                watchForSilentCamera(cameraTried)
            } else videoSource?.stop()
        }
        mediaState.setCamera(on)
    }

    override suspend fun addVideo(): Boolean {
        val started = synchronized(lock) {
            if (closed || !renderVideo || videoSender == null) return false
            if (videoTrack == null) {
                cameraOn = true
                startCamera()
            }
            videoTrack != null
        }
        if (started) mediaState.setCamera(true)
        return started
    }

    override fun switchCamera() {
        if (closed || videoSource == null) return
        val cameras = devices.devices.value.filter { it.kind == MediaDeviceKind.Camera }
        if (cameras.size < 2) return
        val current = cameras.indexOfFirst { it.id == devices.selected.value[MediaDeviceKind.Camera] }
        devices.select(MediaDeviceKind.Camera, cameras[(current + 1) % cameras.size].id)
    }

    private fun cameras() = preferredCameraOrder(dev.onvoid.webrtc.media.MediaDevices.getVideoCaptureDevices()) { it.name }

    override fun setAudioRoute(route: AudioRoute) = Unit

    // A native teardown call can hang with no trace of its own, so log the stuck thread's stack.
    private inline fun <T> reportIfStalled(call: String, block: () -> T): T {
        val caller = Thread.currentThread()
        val watchdog = Timer("call-close-watchdog", true)
        watchdog.schedule(timerTask {
            Logger.e(tag = "WebRtcJava") { "$call still running after ${CLOSE_STALL_MS} ms on ${caller.name}:\n" + caller.stackTrace.joinToString("\n") { "\tat $it" } }
        }, CLOSE_STALL_MS)
        try {
            return block()
        } finally {
            watchdog.cancel()
        }
    }

    override suspend fun close() = withContext(ioDispatcher + NonCancellable) { closeBlocking() }

    internal fun closeBlocking() {
        // Before [lock]: the listener's native thread can be inside a refresh that waits for [lock].
        // The native unregister can spin indefinitely, so it gets a bounded wait instead of holding up the release path.
        if (listenerRegistered.compareAndSet(true, false)) {
            thread(isDaemon = true, name = "call-device-teardown") {
                reportIfStalled("removeDeviceChangeListener") { runCatching { unregisterDeviceListener(deviceListener) } }
            }.join(LISTENER_TEARDOWN_WAIT_MS)
        }
        deviceExecutor.shutdownNow()
        micLevelTimer.cancel()
        // Unregistering waits out an open callback, so nothing schedules on the timer once it is cancelled.
        synchronized(stateLock) {
            stateChannel?.let { channel ->
                runCatching { channel.unregisterObserver() }
                runCatching { channel.close() }
                runCatching { channel.dispose() }
            }
            stateChannel = null
        }
        mediaState.closed()
        mediaStateTimer.cancel()
        synchronized(levelLock) { levelStopped = true }
        synchronized(lock) {
            if (closed) return
            closed = true
            statsTimer.cancel()
            cameraWatch.cancel()
            localFrames?.let { sink -> videoTrack?.let { runCatching { it.removeSink(sink.sink) } } }
            synchronized(remoteLock) {
                remoteAudio?.let { track -> remoteAudioSink?.let { runCatching { track.removeSink(it) } } }
                remoteAudio = null
                remoteFrames?.let { sink -> remoteTrack?.let { runCatching { it.removeSink(sink.sink) } } }
                remoteFrames?.close()
                _remote.value = null
            }
            runCatching { peer.close() }
            runCatching { videoSource?.stop() }
            runCatching { audioTrack?.dispose() }
            runCatching { videoTrack?.dispose() }
            runCatching { videoSource?.dispose() }
            localFrames?.close()
            _local.value = null
            runCatching { factory.dispose() }
            if (ownsAudioDevice || headlessFallback) runCatching { adm.dispose() }
        }
    }

    private companion object {
        const val STREAM_ID = "homebase-call"
        const val STATS_PERIOD_MS = 5_000L
        const val MIC_LEVEL_PERIOD_MS = 100L
        const val CLOSE_STALL_MS = 10_000L
        const val LISTENER_TEARDOWN_WAIT_MS = 1_000L
        const val CAMERA_SILENCE_MS = 3_000L

        // A camera that starts but sends nothing is reported only through the native log, which otherwise goes nowhere.
        val nativeLogs: Unit by lazy {
            Logging.addLogSink(Logging.Severity.WARNING, LogSink { _, message -> Logger.w(tag = "WebRTC") { message.trimEnd() } })
        }
    }
}

/**
 * Built-in cameras first and virtual ones last: AVFoundation lists OBS Virtual Camera first, refuses it
 * ("Cannot use OBS Virtual Camera") and the source then delivers no frame without throwing.
 */
internal fun <T> preferredCameraOrder(devices: List<T>, name: (T) -> String): List<T> =
    devices.sortedBy { device ->
        val label = name(device).lowercase()
        when {
            BUILT_IN_CAMERA_HINTS.any { it in label } -> 0
            VIRTUAL_CAMERA_HINTS.any { it in label } -> 2
            else -> 1
        }
    }

private val BUILT_IN_CAMERA_HINTS = listOf("facetime", "built-in", "integrated")
private val VIRTUAL_CAMERA_HINTS = listOf("virtual", "obs", "snap camera", "ndi", "manycam", "mmhmm")

/** Bounds the video sender to [SendVideoCap]'s bitrate window; webrtc-java exposes no degradation preference. */
internal fun configureVideoSender(sender: RTCRtpSender) {
    val params = sender.parameters
    params.encodings?.forEach {
        it.maxBitrate = SendVideoCap.MAX_BITRATE_BPS
        it.minBitrate = SendVideoCap.MIN_BITRATE_BPS
        it.maxFramerate = SendVideoCap.FPS.toDouble()
    }
    sender.parameters = params
}

internal fun scaleVideoSender(sender: RTCRtpSender, scaleDownBy: Double) {
    val params = sender.parameters
    params.encodings?.forEach { it.scaleResolutionDownBy = scaleDownBy }
    sender.parameters = params
}

internal data class Capability(val width: Int, val height: Int, val frameRate: Int)

/** The capture mode nearest 720p at no more than 30 fps; null when the device lists none. */
internal fun pickCapability(options: List<Capability>): Capability? =
    options.minWithOrNull(
        compareBy<Capability> { kotlin.math.abs(it.width * it.height - 1280 * 720) }
            .thenBy { kotlin.math.abs(minOf(it.frameRate, 30) - 30) + if (it.frameRate > 30) 1 else 0 },
    )

/** Webcams face the user, so their preview is mirrored; virtual, HDMI and wireless (Continuity) sources are not. */
internal fun cameraMirrored(name: String, transport: String?): Boolean {
    val label = name.lowercase()
    if (VIRTUAL_CAMERA_HINTS.any { it in label }) return false
    return transport?.uppercase() !in setOf("HDMI", "WIRELESS")
}

internal class FrameCounter : dev.onvoid.webrtc.media.video.VideoTrackSink {
    val count = java.util.concurrent.atomic.AtomicLong()
    override fun onVideoFrame(frame: dev.onvoid.webrtc.media.video.VideoFrame) {
        count.incrementAndGet()
        frame.release()
    }
}

/** The first camera in [order] not yet [tried], or null when every camera has been given a chance. */
internal fun nextCameraAfterSilence(order: List<String>, tried: List<String>): String? = order.firstOrNull { it !in tried }

// Both ends run this app, so no peer needs a transport per media section: audio, video and data gather candidates once.
internal fun callRtcConfiguration(iceServers: List<CallIceServer>) = RTCConfiguration().apply {
    this.iceServers = iceServers.map { it.toRtc() }
    bundlePolicy = RTCBundlePolicy.MAX_BUNDLE
    rtcpMuxPolicy = RTCRtcpMuxPolicy.REQUIRE
}

// Every server as given by the device's own server; nothing is derived or added.
private fun CallIceServer.toRtc() = RTCIceServer().also {
    it.urls = urls
    it.username = username
    it.password = credential
}

/**
 * [start], with a native failure turned into an exception after [onFailure]: native capture throws java.lang.Error
 * (not Exception) when a device won't start, e.g. a camera another app holds. The JVM's own errors pass through.
 */
internal fun <T> startNative(what: String, onFailure: () -> Unit = {}, start: () -> T): T = try {
    start()
} catch (e: VirtualMachineError) {
    throw e
} catch (e: Throwable) {
    onFailure()
    throw IllegalStateException("$what could not be started: ${e.message ?: e::class.simpleName}", e)
}
