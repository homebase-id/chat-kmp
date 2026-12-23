@file:OptIn(ExperimentalForeignApi::class)

package id.homebase.core.camera

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import co.touchlab.kermit.Logger
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.uploadTempDirectory
import id.homebase.core.audio.AudioSession
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cValue
import kotlinx.cinterop.useContents
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.koin.compose.koinInject
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVMediaType
import platform.AVFoundation.AVCaptureConnection
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVCaptureDeviceFormat
import platform.AVFoundation.AVCaptureDeviceInput
import platform.AVFoundation.AVCaptureDevicePosition
import platform.AVFoundation.AVCaptureDevicePositionBack
import platform.AVFoundation.AVCaptureDevicePositionFront
import platform.AVFoundation.AVCaptureDeviceRotationCoordinator
import platform.AVFoundation.AVCaptureDeviceSubjectAreaDidChangeNotification
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInDualCamera
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInDualWideCamera
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInTripleCamera
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInTrueDepthCamera
import platform.AVFoundation.AVCaptureDeviceTypeBuiltInWideAngleCamera
import platform.AVFoundation.AVCaptureExposureModeAutoExpose
import platform.AVFoundation.AVCaptureExposureModeContinuousAutoExposure
import platform.AVFoundation.AVCaptureFlashMode
import platform.AVFoundation.AVCaptureFlashModeAuto
import platform.AVFoundation.AVCaptureFlashModeOff
import platform.AVFoundation.AVCaptureFlashModeOn
import platform.AVFoundation.AVCaptureFocusModeAutoFocus
import platform.AVFoundation.AVCaptureFocusModeContinuousAutoFocus
import platform.AVFoundation.AVCapturePhotoOutput
import platform.AVFoundation.AVCapturePhotoSettings
import platform.AVFoundation.AVCaptureSession
import platform.AVFoundation.AVCaptureSessionInterruptionEndedNotification
import platform.AVFoundation.AVCaptureSessionInterruptionReasonKey
import platform.AVFoundation.AVCaptureSessionInterruptionReasonVideoDeviceInUseByAnotherClient
import platform.AVFoundation.AVCaptureSessionPresetHigh
import platform.AVFoundation.AVCaptureSessionPresetInputPriority
import platform.AVFoundation.AVCaptureSessionPresetPhoto
import platform.AVFoundation.AVCaptureSessionRuntimeErrorNotification
import platform.AVFoundation.AVCaptureSessionWasInterruptedNotification
import platform.AVFoundation.AVCaptureTorchModeOff
import platform.AVFoundation.AVCaptureTorchModeOn
import platform.AVFoundation.AVCaptureVideoPreviewLayer
import platform.AVFoundation.AVFrameRateRange
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVVideoCodecKey
import platform.AVFoundation.AVVideoCodecTypeJPEG
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.cancelVideoZoomRamp
import platform.AVFoundation.defaultDeviceWithDeviceType
import platform.AVFoundation.displayVideoZoomFactorMultiplier
import platform.AVFoundation.exposureMode
import platform.AVFoundation.maxExposureTargetBias
import platform.AVFoundation.minExposureTargetBias
import platform.AVFoundation.setExposureTargetBias
import platform.AVFoundation.exposurePointOfInterest
import platform.AVFoundation.exposurePointOfInterestSupported
import platform.AVFoundation.focusMode
import platform.AVFoundation.focusPointOfInterest
import platform.AVFoundation.focusPointOfInterestSupported
import platform.AVFoundation.hasFlash
import platform.AVFoundation.hasTorch
import platform.AVFoundation.isExposureModeSupported
import platform.AVFoundation.isFocusModeSupported
import platform.AVFoundation.isTorchModeSupported
import platform.AVFoundation.maxAvailableVideoZoomFactor
import platform.AVFoundation.minAvailableVideoZoomFactor
import platform.AVFoundation.rampToVideoZoomFactor
import platform.AVFoundation.CMVideoDimensionsValue
import platform.CoreMedia.CMClockGetHostTimeClock
import platform.CoreMedia.CMClockGetTime
import platform.CoreMedia.CMFormatDescriptionGetMediaSubType
import platform.CoreMedia.CMVideoDimensions
import platform.CoreMedia.CMVideoFormatDescriptionGetDimensions
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr8BiPlanarFullRange
import platform.CoreVideo.kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
import platform.QuartzCore.CATransaction
import platform.Foundation.NSValue
import platform.AVFoundation.subjectAreaChangeMonitoringEnabled
import platform.AVFoundation.torchMode
import platform.AVFoundation.videoZoomFactor
import platform.AVFoundation.virtualDeviceSwitchOverVideoZoomFactors
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGPointMake
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.writeToURL
import platform.darwin.NSObjectProtocol
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create
import kotlin.coroutines.resume
import kotlin.time.Clock

@Composable
actual fun rememberCameraEngine(recordsVideo: Boolean, lens: CameraLens, warm: CameraEngine?): CameraEngine {
    val fileOps = koinInject<FileOperationsProvider>()
    val engine = remember(warm) { warm as? IosCameraEngine ?: IosCameraEngine(fileOps.uploadTempDirectory(), recordsVideo, lens) }
    DisposableEffect(engine) {
        engine.start()
        onDispose { if (engine !== warm) engine.release() }
    }
    return engine
}

@Composable
actual fun rememberCameraWarmer(): CameraWarmer {
    val fileOps = koinInject<FileOperationsProvider>()
    return remember(fileOps) {
        CameraWarmer { recordsVideo, lens ->
            fun granted(type: AVMediaType) = AVCaptureDevice.authorizationStatusForMediaType(type) == AVAuthorizationStatusAuthorized
            if (granted(AVMediaTypeVideo) && (!recordsVideo || granted(AVMediaTypeAudio))) IosCameraEngine(fileOps.uploadTempDirectory(), recordsVideo, lens).also { it.start() } else null
        }
    }
}

/**
 * Public methods run on main. Everything touching the session, inputs, outputs or device configuration
 * runs on [sessionQueue]: startRunning/commitConfiguration block for hundreds of ms.
 */
internal class IosCameraEngine(
    private val outputDir: String,
    private val recordsVideo: Boolean,
    initialLens: CameraLens,
) : CameraEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val sessionQueue = dispatch_queue_create("id.homebase.camera.session", null)
    // The mic and the recorder: adding the mic blocks for 100+ ms, which must not hold up a photo on the session queue.
    private val recordingQueue = dispatch_queue_create("id.homebase.camera.recording-control", null)

    private val _uiState = MutableStateFlow(CameraUiState(lens = initialLens))
    override val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private val _errors = MutableSharedFlow<CameraError>(extraBufferCapacity = 8)
    override val errors: SharedFlow<CameraError> = _errors.asSharedFlow()

    private val session = AVCaptureSession()
    // The mic gets a session of its own: adding an input to the camera's session reconfigures it and blanks the preview.
    private val audioSession = AVCaptureSession()
    private val photoOutput = AVCapturePhotoOutput()
    private val recorder = VideoRecorder()

    val previewLayer: AVCaptureVideoPreviewLayer = AVCaptureVideoPreviewLayer(session = session).apply {
        videoGravity = AVLayerVideoGravityResizeAspectFill
    }

    // Session-queue state.
    private var backDevice: AVCaptureDevice? = null
    private var frontDevice: AVCaptureDevice? = null
    private var videoInput: AVCaptureDeviceInput? = null
    private var audioInput: AVCaptureDeviceInput? = null
    private var usedMic = false
    private var zoomMultiplier = 1.0

    // Main-thread state.
    private var rotationCoordinator: AVCaptureDeviceRotationCoordinator? = null
    private val photoDelegates = mutableSetOf<PhotoCaptureDelegate>()
    private var recording: VideoRecorder.Callbacks? = null
    // A discarded take still finishing; a new start waits for it.
    private var discarding: VideoRecorder.Callbacks? = null
    private var startAfterDiscard: (() -> Unit)? = null
    private var recordingResult: CompletableDeferred<PlatformFile?>? = null
    private val observers = mutableListOf<NSObjectProtocol>()
    private var subjectAreaObserver: NSObjectProtocol? = null
    private var focusClear: Job? = null
    private var started = false
    private var released = false

    fun start() {
        if (started) return
        started = true
        observeSession()
        _uiState.update { it.copy(awaitingFirstFrame = true) }
        onSessionQueue {
            backDevice = firstDevice(BACK_DEVICE_TYPES, AVCaptureDevicePositionBack)
            frontDevice = firstDevice(FRONT_DEVICE_TYPES, AVCaptureDevicePositionFront)
            val hasBack = backDevice != null
            val hasFront = frontDevice != null
            if (!hasBack && !hasFront) {
                Logger.i(tag = TAG) { "No capture device (simulator?)" }
                _uiState.update { it.copy(isAvailable = false, hasBackLens = false, hasFrontLens = false) }
                _errors.tryEmit(CameraError.NoCamera)
                return@onSessionQueue
            }
            val lens = if (_uiState.value.lens == CameraLens.Front && hasFront || !hasBack) CameraLens.Front else CameraLens.Back
            _uiState.update { it.copy(hasBackLens = hasBack, hasFrontLens = hasFront, lens = lens) }

            session.beginConfiguration()
            val attached = attachVideoInput(lens)
            if (session.canAddOutput(photoOutput)) session.addOutput(photoOutput)
            if (recordsVideo && session.canAddOutput(recorder.videoOutput)) session.addOutput(recorder.videoOutput)
            session.commitConfiguration()
            if (!attached) {
                _errors.tryEmit(CameraError.BindFailed)
                return@onSessionQueue
            }
            configureOutputsForDevice()
            session.startRunning()
            _uiState.update { it.copy(isBound = session.running, supportsSimultaneousVideo = true) }
            if (recordsVideo) onRecordingQueue { startAudioSession() }
        }
    }

    private fun firstDevice(types: List<String?>, position: AVCaptureDevicePosition): AVCaptureDevice? =
        types.firstNotNullOfOrNull { AVCaptureDevice.defaultDeviceWithDeviceType(it, AVMediaTypeVideo, position) }

    /** Session queue, after any commit that changed the device, format or preset. */
    private fun configureOutputsForDevice() {
        val format = currentDevice()?.activeFormat ?: return
        val fourByThree = format.dimensions().let { (w, h) -> w * 3 == h * 4 }
        dispatch_async(dispatch_get_main_queue()) {
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            previewLayer.videoGravity = if (fourByThree) AVLayerVideoGravityResizeAspect else AVLayerVideoGravityResizeAspectFill
            CATransaction.commit()
            _uiState.update { it.copy(previewAspectRatio = if (fourByThree) 3f / 4f else null) }
        }
        choosePhotoSize(format.photoSizes())?.let { (width, height) ->
            photoOutput.maxPhotoDimensions = cValue<CMVideoDimensions> {
                this.width = width
                this.height = height
            }
        }
        // The front camera flashes stills with the screen (Retina Flash) and has no hasFlash LED to ask about.
        val photoFlash = photoOutput.supportedFlashModes.any { (it as? NSNumber)?.longValue == AVCaptureFlashModeOn }
        _uiState.update { it.copy(hasPhotoFlash = photoFlash) }
    }

    /** Recording queue. */
    private fun startAudioSession() {
        // The mic must not stop the user's music; iOS Camera keeps it playing too.
        audioSession.configuresApplicationAudioSessionToMixWithOthers = true
        if (audioSession.canAddOutput(recorder.audioOutput)) audioSession.addOutput(recorder.audioOutput)
        audioSession.startRunning()
    }

    /** Session queue, inside begin/commitConfiguration. */
    private fun attachVideoInput(lens: CameraLens, zoomRatio: Double = 1.0): Boolean {
        val device = (if (lens == CameraLens.Back) backDevice else frontDevice) ?: return false
        videoInput?.let { session.removeInput(it) }
        videoInput = null
        val input = memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            AVCaptureDeviceInput.deviceInputWithDevice(device, err.ptr).also {
                err.value?.let { e -> Logger.e(tag = TAG) { "Device input failed: ${e.localizedDescription}" } }
            }
        } ?: return false
        if (!session.canAddInput(input)) return false
        session.addInput(input)
        videoInput = input
        applyModeFormat(device, _uiState.value.mode)
        configureNewDevice(device, zoomRatio)
        dispatch_async(dispatch_get_main_queue()) { onDeviceActivated(device) }
        return true
    }

    /**
     * Session queue, inside begin/commitConfiguration with [device] attached; false when nothing changed. Photo gets a
     * recordable 4:3 format so a hold from Photo records without reconfiguring, as the Camera app's QuickTake does.
     */
    private fun applyModeFormat(device: AVCaptureDevice, mode: CaptureMode): Boolean {
        val format = if (mode == CaptureMode.Photo) photoModeFormat(device) else null
        if (format != null) {
            if (session.sessionPreset == AVCaptureSessionPresetInputPriority && device.activeFormat == format) return false
            device.withConfigurationLock { activeFormat = format }
            return true
        }
        val preset = listOfNotNull(AVCaptureSessionPresetPhoto.takeIf { mode == CaptureMode.Photo }, AVCaptureSessionPresetHigh)
            .firstOrNull { session.canSetSessionPreset(it) } ?: return false
        if (session.sessionPreset == preset) return false
        session.sessionPreset = preset
        return true
    }

    private fun photoModeFormat(device: AVCaptureDevice): AVCaptureDeviceFormat? {
        val id = device.uniqueID
        photoFormatCache.value[id]?.let { return it.format }
        val chosen = choosePhotoModeFormatFor(device)
        photoFormatCache.update { it + (id to ChosenPhotoFormat(chosen)) }
        return chosen
    }

    private fun choosePhotoModeFormatFor(device: AVCaptureDevice): AVCaptureDeviceFormat? {
        // 10-bit formats can't be recorded as H.264.
        val formats = device.formats.filterIsInstance<AVCaptureDeviceFormat>()
            .filter { CMFormatDescriptionGetMediaSubType(it.formatDescription) in EIGHT_BIT_420 }
        val specs = formats.map { format ->
            val (width, height) = format.dimensions()
            val maxFps = format.videoSupportedFrameRateRanges.maxOfOrNull { (it as? AVFrameRateRange)?.maxFrameRate ?: 0.0 } ?: 0.0
            VideoFormat(width, height, maxFps, format.photoSizes())
        }
        return choosePhotoModeFormat(specs)?.let(formats::get)
    }

    /** [zoomRatio] is a displayed ratio: virtual (multi-lens) devices start on their widest lens, which is below 1×. */
    private fun configureNewDevice(device: AVCaptureDevice, zoomRatio: Double) {
        zoomMultiplier = device.displayVideoZoomFactorMultiplier.takeIf { it > 0.0 } ?: 1.0
        val minFactor = device.minAvailableVideoZoomFactor
        val maxFactor = minOf(device.maxAvailableVideoZoomFactor, MAX_DISPLAY_ZOOM / zoomMultiplier)
        val startFactor = (zoomRatio / zoomMultiplier).coerceIn(minFactor, maxOf(minFactor, maxFactor))
        device.withConfigurationLock {
            videoZoomFactor = startFactor
            if (isFocusModeSupported(AVCaptureFocusModeContinuousAutoFocus)) focusMode = AVCaptureFocusModeContinuousAutoFocus
            subjectAreaChangeMonitoringEnabled = false
        }
        val switchRatios = device.virtualDeviceSwitchOverVideoZoomFactors
            .mapNotNull { (it as? NSNumber)?.doubleValue?.times(zoomMultiplier)?.toFloat() }
        val hasTorch = device.hasTorch
        _uiState.update {
            it.copy(
                zoomRatio = (startFactor * zoomMultiplier).toFloat(),
                minZoom = (minFactor * zoomMultiplier).toFloat(),
                maxZoom = (maxOf(minFactor, maxFactor) * zoomMultiplier).toFloat(),
                lensSwitchRatios = switchRatios,
                hasTorch = hasTorch,
                focusPoint = null,
                focusLocked = false,
                exposureSupported = true,
                exposureBias = 0f,
                exposureMinEv = device.minExposureTargetBias,
                exposureMaxEv = device.maxExposureTargetBias,
            )
        }
        applyTorchOnQueue(device)
    }

    private fun onDeviceActivated(device: AVCaptureDevice) {
        if (released) return
        rotationCoordinator = AVCaptureDeviceRotationCoordinator(device = device, previewLayer = previewLayer)
        applyPreviewRotation()
        subjectAreaObserver?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        subjectAreaObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = AVCaptureDeviceSubjectAreaDidChangeNotification,
            `object` = device,
            queue = NSOperationQueue.mainQueue,
        ) { _: NSNotification? -> resetFocusToContinuous(device) }
    }

    /** Main thread, once [previewLayer] reports it is showing frames: startRunning returns before it does. */
    fun onPreviewShowing() {
        _uiState.update { it.copy(awaitingFirstFrame = false) }
    }

    /** Main thread; also called from the preview view's layoutSubviews when the interface rotates. */
    fun applyPreviewRotation() {
        val angle = rotationCoordinator?.videoRotationAngleForHorizonLevelPreview ?: return
        val connection = previewLayer.connection ?: return
        if (connection.isVideoRotationAngleSupported(angle)) connection.videoRotationAngle = angle
    }

    private fun observeSession() {
        val center = NSNotificationCenter.defaultCenter
        observers += center.addObserverForName(AVCaptureSessionWasInterruptedNotification, session, NSOperationQueue.mainQueue) { note ->
            val reason = (note?.userInfo?.get(AVCaptureSessionInterruptionReasonKey) as? NSNumber)?.longValue
            Logger.w(tag = TAG) { "Session interrupted reason=$reason" }
            _uiState.update { it.copy(isBound = false) }
            // Frames stop: finish the take so stopRecording returns it.
            if (recording != null) onRecordingQueue { recorder.stop() }
            _errors.tryEmit(
                if (reason == AVCaptureSessionInterruptionReasonVideoDeviceInUseByAnotherClient) CameraError.CameraInUse
                else CameraError.Interrupted
            )
        }
        observers += center.addObserverForName(AVCaptureSessionInterruptionEndedNotification, session, NSOperationQueue.mainQueue) { _ ->
            _uiState.update { it.copy(isBound = true) }
        }
        observers += center.addObserverForName(AVCaptureSessionRuntimeErrorNotification, session, NSOperationQueue.mainQueue) { note ->
            Logger.e(tag = TAG) { "Session runtime error: ${note?.userInfo}" }
            _uiState.update { it.copy(isBound = false) }
            _errors.tryEmit(CameraError.BindFailed)
            if (recording != null) onRecordingQueue { recorder.stop() }
            onSessionQueue {
                if (!session.running) session.startRunning()
                _uiState.update { it.copy(isBound = session.running) }
            }
        }
        observers += center.addObserverForName(AVCaptureSessionRuntimeErrorNotification, audioSession, NSOperationQueue.mainQueue) { note ->
            Logger.e(tag = TAG) { "Audio session runtime error: ${note?.userInfo}" }
            onRecordingQueue { if (!audioSession.running) audioSession.startRunning() }
        }
    }

    override fun setLens(lens: CameraLens) {
        val state = _uiState.value
        if (state.lens == lens || recording != null || !state.hasLens(lens)) return
        _uiState.update { it.copy(lens = lens, focusPoint = null, focusLocked = false) }
        onSessionQueue {
            session.beginConfiguration()
            // Read here, not at the tap: a pinch queued after the flip has already moved it.
            val ok = attachVideoInput(lens, _uiState.value.zoomRatio.toDouble())
            session.commitConfiguration()
            if (ok) configureOutputsForDevice() else _errors.tryEmit(CameraError.BindFailed)
        }
    }

    override fun setMode(mode: CaptureMode) {
        if (_uiState.value.mode == mode || recording != null) return
        _uiState.update { it.copy(mode = mode) }
        onSessionQueue {
            val device = currentDevice() ?: return@onSessionQueue
            if (_uiState.value.mode == mode) reconfigureForMode(device, mode)
            applyTorchOnQueue(device)
        }
    }

    private fun reconfigureForMode(device: AVCaptureDevice, mode: CaptureMode) {
        session.beginConfiguration()
        val changed = applyModeFormat(device, mode)
        if (changed) {
            _uiState.update { it.copy(awaitingFirstFrame = true) }
            val factor = (_uiState.value.zoomRatio / zoomMultiplier)
                .coerceIn(device.minAvailableVideoZoomFactor, device.maxAvailableVideoZoomFactor)
            device.withConfigurationLock { videoZoomFactor = factor }
        }
        session.commitConfiguration()
        if (!changed) return
        configureOutputsForDevice()
        dispatch_async(dispatch_get_main_queue()) { _uiState.update { it.copy(awaitingFirstFrame = false) } }
    }

    override fun setMirrorFront(enabled: Boolean) {
        _uiState.update { it.copy(mirrorFront = enabled) }
    }

    override fun setFlash(mode: FlashMode) {
        _uiState.update { it.copy(flashMode = mode) }
    }

    override fun setTorch(on: Boolean) {
        _uiState.update { it.copy(torchOn = on) }
        onSessionQueue { currentDevice()?.let { applyTorchOnQueue(it) } }
    }

    private fun applyTorchOnQueue(device: AVCaptureDevice) {
        val state = _uiState.value
        if (!device.hasTorch) return
        val mode = if (FlashPolicy.effectiveTorch(state.torchOn, state.mode, device.hasTorch)) AVCaptureTorchModeOn else AVCaptureTorchModeOff
        if (device.torchMode == mode || !device.isTorchModeSupported(mode)) return
        device.withConfigurationLock { torchMode = mode }
    }

    /** The rotation coordinator already tracks physical orientation, including with the UI locked to portrait. */
    override fun setCaptureRotation(rotation: QuarterTurn) = Unit

    override fun setZoomRatio(ratio: Float, animate: Boolean) {
        val state = _uiState.value
        val target = state.clampZoom(ratio)
        _uiState.update { it.copy(zoomRatio = target) }
        onSessionQueue {
            val device = currentDevice() ?: return@onSessionQueue
            val factor = (target / zoomMultiplier).coerceIn(device.minAvailableVideoZoomFactor, device.maxAvailableVideoZoomFactor)
            device.withConfigurationLock {
                if (animate) {
                    rampToVideoZoomFactor(factor, withRate = ZOOM_RAMP_RATE)
                } else {
                    cancelVideoZoomRamp()
                    videoZoomFactor = factor
                }
            }
        }
    }

    /** AutoFocus/AutoExpose settle once and then hold; [lock] also stops a subject-area change from releasing them. */
    fun focusAt(layerPoint: CValue<CGPoint>, viewOffset: Offset, lock: Boolean = false) {
        // A tap on the Photo letterbox maps outside the frame.
        val devicePoint = previewLayer.captureDevicePointOfInterestForPoint(layerPoint)
            .useContents { CGPointMake(x.coerceIn(0.0, 1.0), y.coerceIn(0.0, 1.0)) }
        _uiState.update { it.copy(focusPoint = viewOffset, focusLocked = lock) }
        scheduleFocusClear()
        onSessionQueue {
            val device = currentDevice() ?: return@onSessionQueue
            device.withConfigurationLock {
                if (focusPointOfInterestSupported && isFocusModeSupported(AVCaptureFocusModeAutoFocus)) {
                    focusPointOfInterest = devicePoint
                    focusMode = AVCaptureFocusModeAutoFocus
                }
                if (exposurePointOfInterestSupported && isExposureModeSupported(AVCaptureExposureModeAutoExpose)) {
                    exposurePointOfInterest = devicePoint
                    exposureMode = AVCaptureExposureModeAutoExpose
                }
                subjectAreaChangeMonitoringEnabled = !lock
            }
        }
    }

    private fun scheduleFocusClear() {
        focusClear?.cancel()
        if (_uiState.value.focusLocked) return
        focusClear = scope.launch {
            delay(FOCUS_INDICATOR_MS)
            _uiState.update { it.copy(focusPoint = null) }
        }
    }

    override fun setExposureBias(bias: Float) {
        val clamped = bias.coerceIn(-1f, 1f)
        _uiState.update { it.copy(exposureBias = clamped) }
        if (_uiState.value.focusPoint != null) scheduleFocusClear()
        onSessionQueue {
            val device = currentDevice() ?: return@onSessionQueue
            val target = if (clamped >= 0f) clamped * device.maxExposureTargetBias else -clamped * device.minExposureTargetBias
            device.withConfigurationLock { setExposureTargetBias(target, completionHandler = null) }
        }
    }

    private fun resetFocusToContinuous(device: AVCaptureDevice) {
        onSessionQueue {
            device.withConfigurationLock {
                val centre = CGPointMake(0.5, 0.5)
                if (focusPointOfInterestSupported && isFocusModeSupported(AVCaptureFocusModeContinuousAutoFocus)) {
                    focusPointOfInterest = centre
                    focusMode = AVCaptureFocusModeContinuousAutoFocus
                }
                if (exposurePointOfInterestSupported && isExposureModeSupported(AVCaptureExposureModeContinuousAutoExposure)) {
                    exposurePointOfInterest = centre
                    exposureMode = AVCaptureExposureModeContinuousAutoExposure
                }
                subjectAreaChangeMonitoringEnabled = false
            }
        }
    }

    override suspend fun takePhoto(): PlatformFile? {
        val state = _uiState.value
        if (!state.isBound) {
            _errors.tryEmit(CameraError.PhotoFailed("Camera is not running"))
            return null
        }
        val mirror = state.mirrorsCapture
        val angle = rotationCoordinator?.videoRotationAngleForHorizonLevelCapture
        val flash = FlashPolicy.effectivePhotoFlash(state.flashMode, state.hasPhotoFlash).avMode
        val url = newOutputUrl("IMG", "jpg") ?: return null
        return suspendCancellableCoroutine { cont ->
            val delegate = PhotoCaptureDelegate { self, data, error ->
                val written = data != null && data.writeToURL(url, atomically = true)
                dispatch_async(dispatch_get_main_queue()) {
                    photoDelegates.remove(self)
                    if (!written) {
                        Logger.e(tag = TAG) { "Photo capture failed: ${error?.localizedDescription}" }
                        _errors.tryEmit(CameraError.PhotoFailed(error?.localizedDescription))
                    }
                    if (cont.isActive) cont.resume(if (written) PlatformFile(url) else null)
                }
            }
            photoDelegates += delegate
            onSessionQueue {
                photoOutput.connectionWithMediaType(AVMediaTypeVideo)?.configure(mirror, angle)
                val settings = AVCapturePhotoSettings.photoSettingsWithFormat(mapOf<Any?, Any?>(AVVideoCodecKey to AVVideoCodecTypeJPEG))
                settings.maxPhotoDimensions = photoOutput.maxPhotoDimensions
                if (photoOutput.supportedFlashModes.any { (it as? NSNumber)?.longValue == flash }) settings.flashMode = flash
                photoOutput.capturePhotoWithSettings(settings, delegate)
            }
        }
    }

    override fun startRecording(withAudio: Boolean) {
        if (recording != null) return
        val state = _uiState.value
        val mirror = state.mirrorsCapture
        val angle = rotationCoordinator?.videoRotationAngleForHorizonLevelCapture
        val url = newOutputUrl("VID", "mov") ?: return
        val result = CompletableDeferred<PlatformFile?>()
        recordingResult = result
        val audio = withAudio && AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeAudio) == AVAuthorizationStatusAuthorized
        val take = VideoRecorder.Callbacks(
            onStarted = {
                dispatch_async(dispatch_get_main_queue()) {
                    if (!result.isCompleted) {
                        _uiState.update { it.copy(isRecording = true, recordingStartedAtMs = Clock.System.now().toEpochMilliseconds()) }
                    }
                }
            },
            onFinished = { fileUrl, usable, error -> onRecordingFinished(fileUrl, usable, error, result) },
        )
        recording = take
        fun begin() = onRecordingQueue {
            val withMic = audio && startAudioCapture()
            // Rotated and mirrored in the frames themselves: a track transform can't mirror, and receivers ignore one that tries.
            recorder.videoOutput.connectionWithMediaType(AVMediaTypeVideo)?.configure(mirror, angle)
            recorder.begin(url, withMic, notBefore = CMClockGetTime(session.synchronizationClock ?: CMClockGetHostTimeClock()), take)
        }
        if (discarding == null) begin() else startAfterDiscard = ::begin
    }

    /** Recording queue. */
    private fun startAudioCapture(): Boolean {
        if (audioInput != null) return true
        val mic = AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeAudio) ?: return false
        val input = AVCaptureDeviceInput.deviceInputWithDevice(mic, null) ?: return false
        if (!audioSession.canAddInput(input)) return false
        audioSession.addInput(input)
        audioInput = input
        usedMic = true
        return true
    }

    /** Recording queue: the mic is in use only while a take records. */
    private fun stopAudioCapture() {
        audioInput?.let { audioSession.removeInput(it) }
        audioInput = null
    }

    private fun onRecordingFinished(url: NSURL, usable: Boolean, error: NSError?, result: CompletableDeferred<PlatformFile?>) {
        Logger.i(tag = TAG) { "Recording finished usable=$usable" }
        dispatch_async(dispatch_get_main_queue()) {
            onRecordingQueue { stopAudioCapture() }
            // Discarded: a take started since may own the recording state now.
            if (result.isCompleted) {
                NSFileManager.defaultManager.removeItemAtURL(url, null)
                discarding = null
                startAfterDiscard?.also { startAfterDiscard = null }?.invoke()
                return@dispatch_async
            }
            recording = null
            _uiState.update { it.copy(isRecording = false, recordingStartedAtMs = null) }
            if (error != null) {
                Logger.w(tag = TAG) { "Recording finished with error usable=$usable: ${error.localizedDescription}" }
                _errors.tryEmit(CameraError.RecordingFailed(error.localizedDescription))
            }
            if (!usable) NSFileManager.defaultManager.removeItemAtURL(url, null)
            result.complete(if (usable) PlatformFile(url) else null)
        }
    }

    override suspend fun stopRecording(): PlatformFile? {
        val result = recordingResult ?: return null
        if (startAfterDiscard != null) {
            // Stopped while still waiting on a discarded take: it never begins.
            startAfterDiscard = null
            recording = null
            recordingResult = null
            result.complete(null)
            return null
        }
        onRecordingQueue { recorder.stop() }
        return try {
            result.await()
        } finally {
            if (recordingResult === result) recordingResult = null
        }
    }

    override fun discardRecording() {
        val take = recording ?: return
        val result = recordingResult ?: return
        recording = null
        recordingResult = null
        result.complete(null)
        _uiState.update { it.copy(isRecording = false, recordingStartedAtMs = null) }
        if (startAfterDiscard != null) {
            startAfterDiscard = null
            return
        }
        discarding = take
        onRecordingQueue { recorder.stop() }
    }

    override fun release() {
        if (released) return
        released = true
        observers.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
        observers.clear()
        subjectAreaObserver?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        subjectAreaObserver = null
        rotationCoordinator = null
        focusClear?.cancel()
        dispatch_async(recordingQueue) {
            recorder.stop()
            stopAudioCapture()
            Logger.i(tag = TAG) { "Release: stopping audio session running=${audioSession.running} usedMic=$usedMic" }
            if (audioSession.running) audioSession.stopRunning()
            Logger.i(tag = TAG) { "Release: audio session stopped" }
            // The review screen is already playing the take by now.
            if (usedMic) AudioSession.releaseAfterRecording(deactivate = false)
            Logger.i(tag = TAG) { "Release: audio route released" }
        }
        dispatch_async(sessionQueue) {
            currentDevice()?.let { device ->
                if (device.hasTorch && device.torchMode != AVCaptureTorchModeOff) device.withConfigurationLock { torchMode = AVCaptureTorchModeOff }
            }
            if (session.running) session.stopRunning()
        }
        scope.cancel()
    }

    private fun currentDevice(): AVCaptureDevice? = videoInput?.device

    private fun onSessionQueue(block: () -> Unit) {
        if (released) return
        dispatch_async(sessionQueue, block)
    }

    private fun onRecordingQueue(block: () -> Unit) {
        if (released) return
        dispatch_async(recordingQueue, block)
    }

    private fun newOutputUrl(prefix: String, extension: String): NSURL? {
        if (!NSFileManager.defaultManager.createDirectoryAtPath(outputDir, withIntermediateDirectories = true, attributes = null, error = null)) {
            _errors.tryEmit(CameraError.InsufficientStorage)
            return null
        }
        val name = "${prefix}_${Clock.System.now().toEpochMilliseconds()}.$extension"
        return NSURL.fileURLWithPath("$outputDir/$name")
    }

    private companion object {
        const val TAG = "IosCameraEngine"
        const val MAX_DISPLAY_ZOOM = 10.0
        const val ZOOM_RAMP_RATE = 8f
        const val FOCUS_INDICATOR_MS = 3_000L

        val BACK_DEVICE_TYPES = listOf(
            AVCaptureDeviceTypeBuiltInTripleCamera,
            AVCaptureDeviceTypeBuiltInDualWideCamera,
            AVCaptureDeviceTypeBuiltInDualCamera,
            AVCaptureDeviceTypeBuiltInWideAngleCamera,
        )
        val FRONT_DEVICE_TYPES = listOf(
            AVCaptureDeviceTypeBuiltInTrueDepthCamera,
            AVCaptureDeviceTypeBuiltInWideAngleCamera,
        )
    }
}

private fun AVCaptureConnection.configure(mirror: Boolean, rotationAngle: Double?) {
    if (supportsVideoMirroring) {
        automaticallyAdjustsVideoMirroring = false
        videoMirrored = mirror
    }
    if (rotationAngle != null && isVideoRotationAngleSupported(rotationAngle)) videoRotationAngle = rotationAngle
}

private fun AVCaptureDeviceFormat.dimensions(): Pair<Int, Int> =
    CMVideoFormatDescriptionGetDimensions(formatDescription).useContents { width to height }

private fun AVCaptureDeviceFormat.photoSizes(): List<Pair<Int, Int>> =
    supportedMaxPhotoDimensions.mapNotNull { value -> (value as? NSValue)?.CMVideoDimensionsValue?.useContents { width to height } }

private val EIGHT_BIT_420 = setOf(kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange, kCVPixelFormatType_420YpCbCr8BiPlanarFullRange)

private inline fun AVCaptureDevice.withConfigurationLock(block: AVCaptureDevice.() -> Unit) {
    if (lockForConfiguration(null)) {
        try {
            block()
        } finally {
            unlockForConfiguration()
        }
    }
}

private val FlashMode.avMode: AVCaptureFlashMode
    get() = when (this) {
        FlashMode.Off -> AVCaptureFlashModeOff
        FlashMode.Auto -> AVCaptureFlashModeAuto
        FlashMode.On -> AVCaptureFlashModeOn
    }

private class ChosenPhotoFormat(val format: AVCaptureDeviceFormat?)

// A device's formats never change, and walking them all costs on every open, flip and mode switch.
private val photoFormatCache = atomic<Map<String, ChosenPhotoFormat>>(emptyMap())
