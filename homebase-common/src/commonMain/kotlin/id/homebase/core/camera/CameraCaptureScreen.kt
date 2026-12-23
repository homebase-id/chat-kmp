package id.homebase.core.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NoPhotography
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import id.homebase.core.gallery.PlatformGalleryManager
import id.homebase.core.haptics.rememberHaptics
import id.homebase.core.permissions.PermissionType
import id.homebase.core.permissions.createPermissionsManager
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.resources.MR
import id.homebase.resources.camera_permission_body
import id.homebase.resources.camera_permission_denied_body
import id.homebase.resources.camera_permission_denied_title
import id.homebase.resources.camera_permission_open_settings
import id.homebase.resources.camera_permission_retry
import id.homebase.resources.camera_permission_settings_body
import id.homebase.resources.camera_permission_title
import id.homebase.resources.camera_unavailable_body
import id.homebase.resources.camera_unavailable_title
import id.homebase.resources.close
import io.github.vinceglb.filekit.PlatformFile
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

internal const val PERMISSION_PANE_TAG = "camera_permission_pane"
internal const val PERMISSION_ACTION_TAG = "camera_permission_action"
internal const val UNAVAILABLE_TAG = "camera_unavailable"
internal const val HANDOFF_BLOCKER_TAG = "camera_handoff_blocker"

/** The camera window's fade-out; iOS applies it to the preview's UIView, which a Compose layer alpha doesn't reach. */
internal val LocalCameraFade = staticCompositionLocalOf<() -> Float> { { 1f } }

/**
 * A full-screen camera in its own window, so it stacks above sheets and dialogs that launch it. While [handingOff]
 * a delivered capture is on its way to the screen underneath, so the camera takes no input.
 */
@Composable
fun CameraCaptureDialog(
    allowedModes: CameraModes,
    mirrorFront: Boolean = true,
    lens: CameraLens = CameraLens.Back,
    onLensChange: (CameraLens) -> Unit = {},
    warmEngine: CameraEngine? = null,
    handingOff: Boolean = false,
    fade: () -> Float = { 1f },
    origin: Rect? = null,
    reveal: () -> Float = { 1f },
    onWindowDrawn: () -> Unit = {},
    onOpenGallery: (() -> Unit)? = null,
    onResult: (PlatformFile) -> Unit,
    onDismiss: () -> Unit,
) {
    // Loaded out here, from the launching frame, rather than behind the window and the permission check.
    val galleryThumbnail = if (onOpenGallery != null) rememberNewestGalleryThumbnailUri() else null
    Dialog(onDismissRequest = onDismiss, properties = cameraDialogProperties()) {
        CameraWindowEffect()
        LaunchedEffect(Unit) {
            withFrameNanos { }
            onWindowDrawn()
        }
        val shaped = origin != null && previewFollowsComposeTransforms
        val windowAlpha = { fade() * (reveal() * 3f).coerceIn(0f, 1f) }
        CompositionLocalProvider(LocalCameraFade provides windowAlpha) {
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    alpha = windowAlpha()
                    if (shaped) {
                        val handoffScale = 0.94f + 0.06f * fade()
                        scaleX = handoffScale
                        scaleY = handoffScale
                        shape = RevealShape(origin, reveal())
                        clip = true
                    }
                },
            ) {
                CameraCaptureScreen(
                    allowedModes = allowedModes,
                    mirrorFront = mirrorFront,
                    lens = lens,
                    onLensChange = onLensChange,
                    warmEngine = warmEngine,
                    acceptsInput = !handingOff,
                    onOpenGallery = onOpenGallery,
                    galleryThumbnail = galleryThumbnail,
                    onResult = onResult,
                    onDismiss = onDismiss,
                )
                if (handingOff) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .testTag(HANDOFF_BLOCKER_TAG)
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            },
                    )
                }
            }
        }
    }
}

/** A rounded rect that grows from [origin] (in window coordinates) at [progress] 0 to the whole window at 1. */
private class RevealShape(private val origin: Rect, private val progress: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val p = progress.coerceAtLeast(0f)
        val bounds = lerp(origin, Rect(Offset.Zero, size), p)
        val corner = (origin.minDimension * 0.3f * (1f - p)).coerceAtLeast(0f)
        return Outline.Rounded(RoundRect(bounds, CornerRadius(corner)))
    }
}

@Composable
internal fun CameraCaptureScreen(
    allowedModes: CameraModes,
    mirrorFront: Boolean = true,
    lens: CameraLens = CameraLens.Back,
    onLensChange: (CameraLens) -> Unit = {},
    warmEngine: CameraEngine? = null,
    acceptsInput: Boolean = true,
    onOpenGallery: (() -> Unit)? = null,
    galleryThumbnail: String? = null,
    onResult: (PlatformFile) -> Unit,
    onDismiss: () -> Unit,
) {
    HomebaseTheme(darkTheme = true, followsSystemTheme = false, updatesSystemChrome = false) {
        val permissions = rememberCameraPermissions(allowedModes.recordsVideo)
        CompositionLocalProvider(LocalReduceMotion provides rememberReduceMotion()) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim)) {
                if (CameraPermissionGate.opensCamera(permissions.camera, permissions.mic, allowedModes.recordsVideo)) {
                    // Created only once granted: binding without the permission fails instead of waiting.
                    val engine = rememberCameraEngine(recordsVideo = allowedModes.recordsVideo, lens = lens, warm = warmEngine)
                    CameraCaptureContent(
                        engine = engine,
                        allowedModes = allowedModes,
                        mirrorFront = mirrorFront,
                        mic = permissions.mic,
                        onRequestMic = permissions::requestMic,
                        onLensChange = onLensChange,
                        haptics = rememberHaptics(),
                        deviceRotation = rememberDeviceRotation(),
                        displayRotation = rememberDisplayRotation(),
                        acceptsInput = acceptsInput,
                        onResult = onResult,
                        onDismiss = onDismiss,
                        onOpenGallery = onOpenGallery,
                        galleryThumbnail = galleryThumbnail,
                    )
                } else {
                    CameraPermissionPane(
                        // Granted but still asking for the mic: show the same wait as the first status read.
                        state = if (permissions.camera == CameraPermissionState.Granted) CameraPermissionState.Checking else permissions.camera,
                        onAction = permissions::retryCamera,
                        onDismiss = onDismiss,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CameraPermissionPane(
    state: CameraPermissionState,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim)
            .windowInsetsPadding(cameraSafeInsets)
            .testTag(PERMISSION_PANE_TAG),
    ) {
        CameraCloseButton(onClick = onDismiss, iconRotation = { 0f }, modifier = Modifier.padding(8.dp))
        if (state == CameraPermissionState.Checking) {
            StartingIndicator(visible = true, modifier = Modifier.align(Alignment.Center), delayMs = 300)
            return@Box
        }
        val (title, body) = when (state) {
            CameraPermissionState.Denied ->
                stringResource(MR.string.camera_permission_denied_title) to
                    stringResource(MR.string.camera_permission_denied_body)

            CameraPermissionState.PermanentlyDenied ->
                stringResource(MR.string.camera_permission_denied_title) to
                    stringResource(MR.string.camera_permission_settings_body)

            else -> stringResource(MR.string.camera_permission_title) to
                stringResource(MR.string.camera_permission_body)
        }
        val action = when (state) {
            CameraPermissionState.Denied -> stringResource(MR.string.camera_permission_retry)
            CameraPermissionState.PermanentlyDenied -> stringResource(MR.string.camera_permission_open_settings)
            else -> null
        }
        CameraMessage(
            icon = Icons.Outlined.PhotoCamera,
            title = title,
            body = body,
            modifier = Modifier.align(Alignment.Center),
        ) {
            if (action != null) {
                Button(onClick = onAction, modifier = Modifier.testTag(PERMISSION_ACTION_TAG)) { Text(action) }
            }
        }
    }
}

@Composable
internal fun CameraUnavailablePane(onDismiss: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim)
            .windowInsetsPadding(cameraSafeInsets)
            .testTag(UNAVAILABLE_TAG),
    ) {
        CameraMessage(
            icon = Icons.Outlined.NoPhotography,
            title = stringResource(MR.string.camera_unavailable_title),
            body = stringResource(MR.string.camera_unavailable_body),
            modifier = Modifier.align(Alignment.Center),
        ) {
            OutlinedButton(onClick = onDismiss) { Text(stringResource(MR.string.close)) }
        }
    }
}

@Composable
private fun CameraMessage(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier.widthIn(max = 360.dp).padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(112.dp)
                .clip(MaterialShapes.Cookie9Sided.toShape())
                .background(colors.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.onPrimaryContainer,
                modifier = Modifier.size(48.dp),
            )
        }
        Spacer(Modifier.height(28.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            color = colors.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyLarge,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))
        action()
    }
}


@Composable
private fun rememberNewestGalleryThumbnailUri(): String? {
    val manager = koinInject<PlatformGalleryManager>()
    val permissions = createPermissionsManager { _, _, _ -> }
    return produceState<String?>(null, manager, permissions) {
        val canRead = permissions.isPermissionGranted(PermissionType.GALLERY) ||
            permissions.isPermissionGranted(PermissionType.GALLERY_LIMITED)
        if (canRead) value = runCatching { manager.fetchGalleryImages(1) }.getOrNull()?.firstOrNull()?.thumbnailUri
    }.value
}
