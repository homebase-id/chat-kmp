package id.homebase.chat.calling

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.core.widget.rememberContactName
import id.homebase.api.common.OdinId
import id.homebase.chat.services.calling.CallPictureInPictureEffect
import id.homebase.chat.services.calling.CallService
import id.homebase.chat.services.calling.CallVideoRenderers
import id.homebase.chat.services.calling.LocalCallVideoRenderers
import id.homebase.chat.services.calling.rememberInPictureInPicture
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.avatars.AvatarOptions
import id.homebase.resources.MR
import id.homebase.resources.call_end_confirm_body
import id.homebase.resources.call_end_confirm_title
import id.homebase.resources.call_device_disconnected
import id.homebase.resources.call_device_change
import id.homebase.resources.call_device_returned
import id.homebase.resources.call_device_switch_failed
import id.homebase.resources.call_device_switch_failed_using
import id.homebase.resources.call_device_switch_back
import id.homebase.chat.services.calling.MediaDeviceKind
import id.homebase.chat.services.calling.MediaDeviceNotice
import id.homebase.resources.call_end_keep
import id.homebase.resources.call_hang_up
import id.homebase.core.util.KeepScreenOn
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Lays the call overlay over [content], hiding [content] from screen readers while the call screen covers it. */
@Composable
fun CallHost(viewModel: CallViewModel, modifier: Modifier = Modifier, showCall: Boolean = true, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalCallPermissionGate provides rememberCallPermissionGate()) {
        val active = showCall && koinInject<CallService>().available
        val ui by viewModel.uiState.collectAsStateWithLifecycle()
        val covered = active && ui.visible && !ui.minimized
        // content() stays at one place in the tree, so hiding the call never rebuilds the app under it.
        Box(modifier) {
            Box(if (covered) Modifier.clearAndSetSemantics {} else Modifier) { content() }
            if (active) {
                val name = rememberPeerName(ui.peer)
                CallOverlay(
                    viewModel = viewModel,
                    ui = ui,
                    peerName = name,
                    avatar = { size -> ui.peer?.let { PeerAvatar(it, name, size) } },
                )
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun CallOverlay(
    viewModel: CallViewModel,
    ui: CallUiState,
    peerName: String,
    avatar: @Composable (Dp) -> Unit,
    modifier: Modifier = Modifier,
    onMinimize: () -> Unit = viewModel::minimize,
    topInset: Dp = 0.dp,
    onToggleMini: (() -> Unit)? = null,
) {
    val gate = LocalCallPermissionGate.current
    val inPip = rememberInPictureInPicture()
    KeepScreenOn(ui.keepScreenAwake)
    if (ui.visible) {
        CallPictureInPictureEffect(
            eligible = ui.pipEligible,
            remote = ui.videos.remote,
            local = ui.videos.local.takeIf { ui.localVideo },
            muted = ui.muted,
            onToggleMute = viewModel::toggleMute,
            onHangup = viewModel::hangup,
            onRestore = viewModel::restore,
        )
    }
    val events = rememberCallEvents(viewModel)
    val snackbar = events.snackbar
    val deviceMenu = events.deviceMenu
    val hold = remember { ChromeHold() }
    val chrome = remember { CallChromeState() }
    CompositionLocalProvider(LocalChromeHold provides hold) { HoldChromeWhile(events.dialogOpen) }
    HoldCallChrome(events.dialogOpen, chrome)
    val reportProblem = rememberCallProblemReporter { viewModel.uiState.value.callId }
    val actions = remember(viewModel, gate, onMinimize, onToggleMini, reportProblem) {
        CallScreenActions(
            accept = { gate.run(video = viewModel.uiState.value.isVideoCall) { camera -> viewModel.accept(cameraGranted = camera) } },
            decline = viewModel::decline,
            hangup = viewModel::hangup,
            toggleMute = viewModel::toggleMute,
            toggleVideo = {
                if (viewModel.uiState.value.localVideo) viewModel.setVideo(false)
                else gate.run(video = true) { granted -> if (granted) viewModel.setVideo(true) }
            },
            switchCamera = viewModel::switchCamera,
            setRoute = viewModel::setRoute,
            onVerificationClick = { events.verification = true },
            retry = { gate.run(video = viewModel.uiState.value.placedWithVideo) { video -> viewModel.retry(video) } },
            close = viewModel::close,
            minimize = onMinimize,
            endFromKeyboard = viewModel::endFromKeyboard,
            selectDevice = viewModel::selectDevice,
            toggleMini = onToggleMini,
            reportProblem = reportProblem,
        )
    }

    val renderers = remember { CallVideoRenderers() }
    DisposableEffect(renderers) { onDispose { renderers.keepOnly(emptyList()) } }
    LaunchedEffect(ui.videos) { renderers.keepOnly(listOfNotNull(ui.videos.remote, ui.videos.local)) }
    // Composed only while needed so it registers after the NavHost's handler and wins the back gesture.
    if (ui.visible && ui.inProgress && !ui.minimized && !inPip) {
        @Suppress("DEPRECATION")
        BackHandler(onBack = viewModel::minimize)
    }

    val surface = when {
        inPip -> CallSurface.PictureInPicture
        ui.tileVisible -> CallSurface.Tile
        else -> CallSurface.Full
    }
    CompositionLocalProvider(LocalCallVideoRenderers provides renderers, LocalMicLevel provides viewModel.micLevel) {
        Box(modifier) {
            CallLayer(visible = ui.visible && (!ui.minimized || surface != CallSurface.Full), surface = surface, onPressed = viewModel::holdDismissal) { shown ->
                when (shown) {
                    CallSurface.Tile -> FloatingCallTile(
                        ui = ui,
                        peerName = peerName,
                        avatar = avatar,
                        onExpand = viewModel::restore,
                        onToggleMute = viewModel::toggleMute,
                        onHangup = viewModel::hangup,
                    )
                    CallSurface.PictureInPicture -> CallPipLayout(ui, avatar)
                    CallSurface.Full -> CallScreen(ui = ui, peerName = peerName, avatar = avatar, actions = actions, topInset = topInset, deviceMenu = deviceMenu, hold = hold, chrome = chrome)
                }
            }
            if (ui.visible && !inPip) {
                CallDeviceSnackbarHost(snackbar, Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = topInset + SnackbarBelowNamePill))
            }
            if (ui.pillVisible && !inPip) {
                OngoingCallPill(
                    ui = ui,
                    peerName = peerName,
                    onClick = viewModel::restore,
                    modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 8.dp),
                )
            }
        }
    }

    CallEventDialogs(events, viewModel, ui.verificationCode)
}

internal class CallEventState {
    var verification by mutableStateOf(false)
    var confirmEnd by mutableStateOf(false)
    val snackbar = SnackbarHostState()
    val deviceMenu = mutableStateOf<MediaDeviceKind?>(null)
    val dialogOpen get() = verification || confirmEnd
}

@Composable
internal fun rememberCallEvents(viewModel: CallViewModel): CallEventState {
    val state = remember { CallEventState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                CallUiEvent.ShowVerification -> state.verification = true
                CallUiEvent.ConfirmEnd -> { state.deviceMenu.value = null; state.confirmEnd = true }
                is CallUiEvent.Device -> scope.launch { showDeviceNotice(state, event.notice, viewModel) }
            }
        }
    }
    return state
}

private suspend fun showDeviceNotice(state: CallEventState, event: MediaDeviceNotice, viewModel: CallViewModel) {
    when (event) {
        is MediaDeviceNotice.Disconnected -> {
            val visuals = DeviceSnackbarVisuals(getString(MR.string.call_device_disconnected, event.name, event.fallbackName), getString(MR.string.call_device_change), event.kind)
            // The speaker list lives in the mic's audio menu, so both open at the mic chevron.
            if (state.snackbar.showSnackbar(visuals) == SnackbarResult.ActionPerformed) {
                state.deviceMenu.value = if (event.kind == MediaDeviceKind.Camera) MediaDeviceKind.Camera else MediaDeviceKind.Mic
            }
        }
        is MediaDeviceNotice.SwitchFailed -> {
            val message = event.stillUsingName?.let { getString(MR.string.call_device_switch_failed_using, event.name, it) }
                ?: getString(MR.string.call_device_switch_failed, event.name)
            state.snackbar.showSnackbar(DeviceSnackbarVisuals(message, null, event.kind))
        }
        is MediaDeviceNotice.Returned -> {
            val visuals = DeviceSnackbarVisuals(getString(MR.string.call_device_returned, event.name), getString(MR.string.call_device_switch_back), event.kind)
            if (state.snackbar.showSnackbar(visuals) == SnackbarResult.ActionPerformed) viewModel.selectDevice(event.kind, event.id)
        }
    }
}

@Composable
internal fun CallEventDialogs(events: CallEventState, viewModel: CallViewModel, code: String?) {
    // The flag outlives a call that ends with the sheet open; clear it so the next call's code doesn't pop it.
    LaunchedEffect(code == null) { if (code == null) events.verification = false }
    if (events.verification && code != null) CallVerificationSheet(code) { events.verification = false }
    if (events.confirmEnd) {
        AlertDialog(
            onDismissRequest = { events.confirmEnd = false },
            title = { Text(stringResource(MR.string.call_end_confirm_title)) },
            text = { Text(stringResource(MR.string.call_end_confirm_body)) },
            confirmButton = {
                Button(
                    onClick = { events.confirmEnd = false; viewModel.hangup() },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                ) { Text(stringResource(MR.string.call_hang_up)) }
            },
            dismissButton = { TextButton(onClick = { events.confirmEnd = false }) { Text(stringResource(MR.string.call_end_keep)) } },
        )
    }
}

internal enum class CallSurface { Full, PictureInPicture, Tile }

/** A full-screen surface swallows every touch and reports presses through [onPressed], so a press never lands on the app under the ended screen. */
@Composable
internal fun CallLayer(visible: Boolean, surface: CallSurface, onPressed: (Boolean) -> Unit = {}, content: @Composable (CallSurface) -> Unit) {
    val last = remember { arrayOf(surface) }
    if (visible) last[0] = surface
    val shown = last[0]
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + slideInVertically { it / 8 },
        exit = fadeOut() + slideOutVertically { it / 8 },
    ) {
        if (shown == CallSurface.Tile) {
            content(shown)
        } else {
            Box(Modifier.fillMaxSize().holdWhilePressed(onPressed).swallowTaps()) { content(shown) }
        }
    }
}

private fun Modifier.holdWhilePressed(onPressed: (Boolean) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        onPressed(true)
        try {
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
            } while (event.changes.any { it.pressed })
        } finally {
            onPressed(false)
        }
    }
}

@Composable
internal fun rememberPeerName(odinId: String?): String = when {
    odinId == null -> ""
    // A ring push's sender isn't checked: a malformed one shows as it came rather than crash the call screen.
    !OdinId.isValid(odinId) -> odinId
    else -> rememberContactName(OdinId(odinId))
}

@Composable
internal fun rememberPeerName(odinId: String, displayName: suspend (OdinId) -> String?): String {
    var name by remember(odinId) { mutableStateOf(odinId) }
    LaunchedEffect(odinId) {
        runCatching { displayName(OdinId(odinId)) }.getOrNull()?.let { name = it }
    }
    return name
}

@Composable
internal fun PeerAvatar(odinId: String, name: String, size: Dp) {
    IdentityAvatar(
        odinId = OdinId(odinId),
        displayName = name,
        options = AvatarOptions(size = size, fontSize = (size.value / 3).sp),
    )
}

private fun Modifier.swallowTaps(): Modifier = pointerInput(Unit) { detectTapGestures { } }

/** Under the name pill, clear of the dock: a notice there never sits on the controls it asks the user to use. */
private val SnackbarBelowNamePill = 80.dp
