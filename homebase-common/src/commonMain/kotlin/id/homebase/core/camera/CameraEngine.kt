package id.homebase.core.camera

import androidx.compose.runtime.Composable
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

interface CameraEngine {
    val uiState: StateFlow<CameraUiState>
    val errors: SharedFlow<CameraError>

    /** Keeps the current zoom ratio, clamped to the new lens's range. */
    fun setLens(lens: CameraLens)

    /** [ratio] is the displayed ratio (1 = main wide lens), so ultra-wide sits below 1. */
    fun setZoomRatio(ratio: Float, animate: Boolean = false)

    fun setFlash(mode: FlashMode)
    fun setTorch(on: Boolean)
    fun setMode(mode: CaptureMode)

    /** Android bakes video mirroring into the bound use case, so the preference must be known before capture. */
    fun setMirrorFront(enabled: Boolean)

    fun setCaptureRotation(rotation: QuarterTurn)

    /** The rotation the UI is laid out in; Android rebuilds the preview's target rotation when it changes. */
    fun setDisplayRotation(rotation: QuarterTurn) = Unit

    /** -1..1 of the lens's exposure compensation range; a new focus point resets it to 0. */
    fun setExposureBias(bias: Float)

    suspend fun takePhoto(): PlatformFile?

    fun startRecording(withAudio: Boolean)

    /**
     * Stops the current recording and returns its file. A recording that already finalized on its own
     * (backgrounding, interruption, storage) is returned here too, once.
     */
    suspend fun stopRecording(): PlatformFile?

    /**
     * Stops the current recording and deletes it, reporting no error and leaving [stopRecording] nothing to return:
     * for a hold that turned out to be a tap. Works before the recorder has reported its start, clears
     * [CameraUiState.isRecording] before it returns, and does nothing when no recording is running.
     * A [startRecording] right after it starts a new one.
     */
    fun discardRecording()

    fun release()
}

/**
 * Create only after camera permission is granted: binding without it fails rather than waiting.
 * Opens on [lens], or on the other one when the device lacks it; [lens] is read only when the engine is created.
 * A [warm] engine from [CameraWarmer] is adopted instead of opening a second camera; its owner (the launcher) releases it, not this call.
 * With [recordsVideo] a granted mic is attached while the session is first configured: on iOS, adding it to a
 * running session blanks the preview.
 */
@Composable
expect fun rememberCameraEngine(recordsVideo: Boolean, lens: CameraLens, warm: CameraEngine? = null): CameraEngine

/** Opens the camera on [lens] before its UI composes, as [rememberCameraEngine] would; null when permission isn't granted yet, video's mic included: the screen asks for it first, and a camera opened behind that prompt doesn't get its preview. The caller owns what it returns. */
fun interface CameraWarmer {
    fun warm(recordsVideo: Boolean, lens: CameraLens): CameraEngine?
}

@Composable
expect fun rememberCameraWarmer(): CameraWarmer
