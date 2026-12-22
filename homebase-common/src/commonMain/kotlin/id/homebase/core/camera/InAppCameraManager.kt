package id.homebase.core.camera

import androidx.compose.animation.core.Animatable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import id.homebase.core.settings.UserPreferences
import id.homebase.core.settings.rememberMirrorFrontCamera
import id.homebase.core.util.PlatformCameraManager
import io.github.vinceglb.filekit.PlatformFile
import co.touchlab.kermit.Logger
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.compose.koinInject
import kotlin.time.TimeSource

// A receiver that never reports its content drawn can't hold the camera over the app for longer than this.
internal const val HANDOFF_CEILING_MS = 1_500L

/** True once the receiver reported the capture drawn, false when the ceiling ran out first. */
internal suspend fun awaitHandoff(handoff: CaptureHandoff, epoch: Int, ceilingMs: Long = HANDOFF_CEILING_MS): Boolean =
    withTimeoutOrNull(ceilingMs) { handoff.awaitShown(epoch) } != null

@Stable
class InAppCameraLauncher internal constructor() : PlatformCameraManager {
    internal val handoff = CaptureHandoff()
    internal var isOpen by mutableStateOf(false)
    internal var galleryRequested by mutableStateOf(false)
    /** Set while a delivered capture waits for its receiver to draw it, see [resultShown]. */
    internal var handoffEpoch by mutableStateOf<Int?>(null)
    internal var warmer: CameraWarmer? = null
    internal var warmEngine: CameraEngine? = null
    internal var lastLens: () -> CameraLens = { CameraLens.Back }
    internal var openLens = CameraLens.Back
    internal var recordsVideo = false
    internal var origin: Rect? = null
    internal var collapsing by mutableStateOf(false)

    override fun launch() = open(origin = null)

    override fun launchFrom(origin: Rect) = open(origin)

    private fun open(origin: Rect?) {
        if (isOpen) return
        this.origin = origin
        openLens = lastLens()
        warmEngine = warmer?.warm(recordsVideo, openLens)
        isOpen = true
    }

    override fun resultShown() = handoff.contentShown()

    internal fun close() {
        isOpen = false
        collapsing = false
        handoffEpoch = null
    }

    internal fun releaseWarmEngine() {
        warmEngine?.release()
        warmEngine = null
    }
}

@Composable
fun rememberInAppCameraManager(
    allowedModes: CameraModes,
    awaitResultShown: Boolean = false,
    onOpenGallery: (() -> Unit)? = null,
    onResult: (PlatformFile?) -> Unit,
): InAppCameraLauncher {
    val launcher = remember { InAppCameraLauncher() }
    val preferences = koinInject<UserPreferences>()
    launcher.warmer = rememberCameraWarmer()
    launcher.lastLens = { preferences.cameraLens }
    launcher.recordsVideo = allowedModes.recordsVideo
    val currentOnResult by rememberUpdatedState(onResult)
    val currentOnOpenGallery by rememberUpdatedState(onOpenGallery)
    if (launcher.isOpen) {
        val fade = remember { Animatable(1f) }
        val origin = launcher.origin
        val stillMotion = rememberReduceMotion()
        val reveal = remember { Animatable(if (origin == null || stillMotion) 1f else 0f) }
        val expandSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
        val collapseSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
        var windowDrawn by remember { mutableStateOf(false) }
        // The dialog window takes a few frames to appear; expanding before then plays the motion off screen.
        LaunchedEffect(windowDrawn) { if (windowDrawn) reveal.animateTo(1f, expandSpec) }
        if (launcher.collapsing) {
            LaunchedEffect(Unit) {
                reveal.animateTo(0f, collapseSpec)
                launcher.close()
                currentOnResult(null)
            }
        }
        val epoch = launcher.handoffEpoch
        if (epoch != null) {
            val exitSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
            LaunchedEffect(epoch) {
                val waiting = TimeSource.Monotonic.markNow()
                if (awaitHandoff(launcher.handoff, epoch)) {
                    Logger.d(tag = "InAppCamera") { "Capture receiver drew it after ${waiting.elapsedNow().inWholeMilliseconds} ms" }
                } else {
                    Logger.w(tag = "InAppCamera") { "Capture receiver never reported it drawn; closing at the ceiling" }
                }
                fade.animateTo(0f, exitSpec)
                launcher.close()
            }
        }
        // Released only after the dialog leaves composition: CameraX clears the preview a frame early otherwise.
        DisposableEffect(launcher) {
            onDispose { launcher.releaseWarmEngine() }
        }
        CameraCaptureDialog(
            allowedModes = allowedModes,
            mirrorFront = rememberMirrorFrontCamera(),
            lens = launcher.openLens,
            onLensChange = { preferences.cameraLens = it },
            warmEngine = launcher.warmEngine,
            handingOff = epoch != null || launcher.collapsing,
            fade = { fade.value },
            origin = origin,
            reveal = { reveal.value },
            onWindowDrawn = { windowDrawn = true },
            onOpenGallery = if (onOpenGallery == null) null else {
                {
                    launcher.close()
                    launcher.galleryRequested = true
                }
            },
            onResult = { file ->
                if (awaitResultShown) launcher.handoffEpoch = launcher.handoff.begin() else launcher.close()
                currentOnResult(file)
            },
            onDismiss = {
                val delivered = launcher.handoffEpoch != null
                when {
                    launcher.collapsing -> Unit
                    !delivered && origin != null && !stillMotion -> launcher.collapsing = true
                    else -> {
                        launcher.close()
                        if (!delivered) currentOnResult(null)
                    }
                }
            },
        )
    } else if (launcher.galleryRequested) {
        // iOS presents the picker on the key window, which stays the camera dialog's until it leaves composition.
        LaunchedEffect(Unit) {
            launcher.galleryRequested = false
            currentOnOpenGallery?.invoke()
        }
    }
    return launcher
}
