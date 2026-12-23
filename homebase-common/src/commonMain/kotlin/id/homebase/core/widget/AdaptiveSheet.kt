package id.homebase.core.widget

import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarHost
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import id.homebase.resources.MR
import id.homebase.resources.snackbar_dismiss
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.window.core.layout.WindowSizeClass
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Stable
class AdaptiveSheetScope internal constructor(
    private val sheetState: SheetState?,
    private val scope: CoroutineScope,
    private val onDismiss: State<() -> Unit>,
    private val dismissing: MutableState<Boolean>,
    private val beginExit: (((() -> Unit)) -> Unit)? = null,
) {
    /** True on the wide branch, whose dialog already insets the content's top, where the sheet's drag handle would sit. */
    val isDialog: Boolean get() = sheetState == null

    /** To full height; a dialog already shows all of it. */
    suspend fun expand() {
        sheetState?.expand()
    }

    fun dismiss(then: () -> Unit = onDismiss.value) {
        if (dismissing.value) return
        if (sheetState == null) {
            val begin = beginExit ?: return then()
            dismissing.value = true
            return begin(then)
        }
        val state = sheetState
        dismissing.value = true
        scope.launch { state.hide() }.invokeOnCompletion {
            if (state.isVisible) dismissing.value = false else then()
        }
    }
}

/** Where an [AdaptiveSheet] is, for content that keeps itself in view above it. */
@OptIn(ExperimentalMaterial3Api::class)
@Stable
class AdaptiveSheetEdge {
    internal var sheetState: SheetState? by mutableStateOf(null)
    var isDialog: Boolean by mutableStateOf(false)
        internal set

    /** The compact sheet has come to rest open. */
    val isSettledOpen: Boolean
        get() = sheetState?.let { it.currentValue != SheetValue.Hidden && it.currentValue == it.targetValue } == true

    /** The compact sheet's top, in window pixels. */
    val top: Float? get() = sheetState?.takeIf { it.hasExpandedState }?.requireOffset()

    internal var measured: SheetMeasure? by mutableStateOf(null)

    /** Where the compact sheet comes to rest open, in window pixels, once it has been measured; it moves as the sheet's content grows. */
    val restTop: Float?
        get() {
            val sheet = measured?.takeIf { sheetState != null && it.sheetHeight > 0 } ?: return null
            val open = (sheet.fullHeight - sheet.sheetHeight).coerceAtLeast(0).toFloat()
            return if (sheet.opensFully) open else maxOf(sheet.fullHeight / 2f, open)
        }
}

/** What Material computes a sheet's anchors from: it rests half open, lower if it's shorter, all the way if it [opensFully]. */
internal data class SheetMeasure(val fullHeight: Int, val sheetHeight: Int, val opensFully: Boolean)

/**
 * Presents transient content adaptively: a bottom sheet on compact (phone) widths,
 * a centered constrained dialog on medium+ widths (tablet / desktop), where a
 * full-width bottom sheet looks wrong. Callers supply the same inner content for
 * both — typically a Column with its own padding whose body scrolls while its buttons stay
 * outside the scroll: the sheet caps its height, and an unscrolled body squeezes them out.
 *
 * Close from [content] with [AdaptiveSheetScope.dismiss]: flipping the caller's flag directly
 * removes the sheet from composition, so it vanishes instead of animating out. On the wide branch
 * dismiss(), Esc, back and click-outside all run the exit before calling [onDismiss].
 *
 * @param expandFully opens at full height instead of half — for content whose primary action
 *   sits below a form the user would otherwise have to scroll to reach.
 * @param maxWidth caps the wide (dialog) branch only; the compact sheet is always full width.
 * @param dismissible false pins the sheet open while the caller has work in flight. Gating
 *   [onDismiss] would not: `ModalBottomSheet` runs `hide()` *before* consulting `onDismissRequest`,
 *   so a refused dismissal leaves an invisible sheet mounted with no way to bring it back.
 * @param scrimColor compact branch only.
 * @param edge reports where the sheet is while it's up.
 * @param contentWindowInsets compact branch only. Content that sizes itself off the sheet's own
 *   height (`fillMaxHeight(fraction)`) must pass zero here — the default insets pad inside the
 *   draggable surface, so height tracks position and the anchors oscillate on fling.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AdaptiveSheet(
    onDismiss: () -> Unit,
    dismissible: Boolean = true,
    expandFully: Boolean = false,
    maxWidth: Dp = 520.dp,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    edge: AdaptiveSheetEdge? = null,
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.modalWindowInsets },
    dragHandle: Boolean = true,
    content: @Composable AdaptiveSheetScope.() -> Unit,
) {
    ReportOverlay()
    val currentOnDismiss = rememberUpdatedState(onDismiss)
    val scope = rememberCoroutineScope()
    val dismissing = remember { mutableStateOf(false) }
    if (adaptiveSheetIsWide()) {
        val transition = remember { MutableTransitionState(false).apply { targetState = true } }
        val pendingThen = remember { mutableStateOf<(() -> Unit)?>(null) }
        val wideScope = remember {
            AdaptiveSheetScope(null, scope, currentOnDismiss, dismissing) { then ->
                pendingThen.value = then
                transition.targetState = false
            }
        }
        if (edge != null) {
            DisposableEffect(edge) {
                edge.isDialog = true
                onDispose { edge.isDialog = false }
            }
        }
        LaunchedEffect(pendingThen.value) {
            val then = pendingThen.value ?: return@LaunchedEffect
            snapshotFlow { transition.isIdle && !transition.currentState }.first { it }
            then()
        }
        Dialog(
            onDismissRequest = { wideScope.dismiss() },
            properties = DialogProperties(
                dismissOnBackPress = dismissible,
                dismissOnClickOutside = dismissible,
                usePlatformDefaultWidth = false,
            ),
        ) {
            val motion = MaterialTheme.motionScheme
            AnimatedVisibility(
                visibleState = transition,
                enter = scaleIn(motion.defaultSpatialSpec(), initialScale = 0.9f) +
                    fadeIn(motion.defaultEffectsSpec()),
                exit = scaleOut(motion.defaultSpatialSpec(), targetScale = 0.9f) +
                    fadeOut(motion.defaultEffectsSpec()),
            ) {
                Surface(
                    shape = MaterialTheme.shapes.extraLarge,
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .padding(24.dp)
                        .widthIn(max = maxWidth)
                        .heightIn(max = 680.dp),
                ) {
                    // Stands in for the drag handle's height: sheet content pads start/end/bottom only.
                    Box(Modifier.padding(top = 24.dp)) { WithScreenSnackbar { wideScope.content() } }
                }
            }
        }
    } else {
        // The drag handle's *tap* survives sheetGesturesEnabled = false; confirmValueChange is the
        // only thing that stops it, and it gates our own hide() too. Kept identity-stable — the
        // sheet state is keyed on this lambda.
        val canDismiss = rememberUpdatedState(dismissible)
        val sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = if (expandFully) setOf(SheetValue.Hidden, SheetValue.Expanded) else SheetValue.entries.toSet(),
            confirmValueChange = remember {
                { it != SheetValue.Hidden || canDismiss.value || dismissing.value }
            },
        )
        val sheetScope = remember(sheetState) {
            AdaptiveSheetScope(sheetState, scope, currentOnDismiss, dismissing)
        }
        if (edge != null) {
            DisposableEffect(edge, sheetState) {
                edge.sheetState = sheetState
                onDispose {
                    edge.sheetState = null
                    edge.measured = null
                }
            }
        }
        val screenIme = WindowInsets.ime
        val motion = MaterialTheme.motionScheme
        // Material hides a sheet with its fast effects spring, which on a scrim-free sheet reads as vanishing; it leaves as it came.
        val sheetMotion = remember(motion) { object : MotionScheme by motion { override fun <T> fastEffectsSpec() = motion.defaultSpatialSpec<T>() } }
        MaterialTheme(motionScheme = sheetMotion) { ModalBottomSheet(
            onDismissRequest = onDismiss,
            // Outermost on the sheet's surface: the height constraint and size its anchors are computed from.
            modifier = if (edge == null) Modifier else Modifier.layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                edge.measured = SheetMeasure(constraints.maxHeight, placeable.height, opensFully = expandFully)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            },
            sheetState = sheetState,
            scrimColor = scrimColor,
            sheetGesturesEnabled = dismissible,
            dragHandle = if (dragHandle) { { BottomSheetDefaults.DragHandle() } } else null,
            contentWindowInsets = {
                KeyboardLiftedSheetInsets(contentWindowInsets(), screenIme, WindowInsets.ime, WindowInsets.navigationBars)
            },
            properties = ModalBottomSheetProperties(
                shouldDismissOnBackPress = dismissible,
                shouldDismissOnClickOutside = dismissible,
            ),
        ) {
            MaterialTheme(motionScheme = motion) { WithScreenSnackbar { sheetScope.content() } }
        } }
    }
}

private class ScreenSnackbar(val hostState: SnackbarHostState) {
    val openSheets = mutableStateListOf<Any>()
}

private val LocalScreenSnackbar = staticCompositionLocalOf<ScreenSnackbar?> { null }

/** Every [AdaptiveSheet] in [content] shows [hostState]'s messages while it's the top one open: under it, the screen's are out of sight. */
@Composable
fun ProvideScreenSnackbar(hostState: SnackbarHostState, content: @Composable () -> Unit) {
    val snackbar = remember(hostState) { ScreenSnackbar(hostState) }
    CompositionLocalProvider(LocalScreenSnackbar provides snackbar, content = content)
}

/** A screen's own snackbar host: it steps aside while a sheet shows its messages. */
@Composable
fun ScreenSnackbarHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
    val snackbar = LocalScreenSnackbar.current
    if (snackbar?.hostState != hostState || snackbar.openSheets.isEmpty()) SnackbarHost(hostState, modifier)
}

@Composable
private fun WithScreenSnackbar(content: @Composable () -> Unit) {
    val snackbar = LocalScreenSnackbar.current ?: return content()
    val sheet = remember { Any() }
    DisposableEffect(snackbar) {
        snackbar.openSheets += sheet
        onDispose { snackbar.openSheets -= sheet }
    }
    Box {
        content()
        // Over the top: at the bottom it covers the buttons, and given its own room it moves them.
        if (snackbar.openSheets.lastOrNull() === sheet) {
            SnackbarHost(snackbar.hostState, Modifier.align(Alignment.TopCenter)) { DismissibleSnackbar(it) }
        }
    }
}

// A tap or a sideways swipe puts it away, so the controls it covers are a touch away.
@Composable
private fun DismissibleSnackbar(data: SnackbarData) {
    var dragged by remember(data) { mutableFloatStateOf(0f) }
    val away = with(LocalDensity.current) { 96.dp.toPx() }
    Snackbar(
        data,
        modifier = Modifier
            .graphicsLayer { translationX = dragged }
            .draggable(
                rememberDraggableState { dragged += it },
                Orientation.Horizontal,
                onDragStopped = { if (abs(dragged) > away) data.dismiss() else dragged = 0f },
            )
            .clickable(onClickLabel = stringResource(MR.string.snackbar_dismiss)) { data.dismiss() },
    )
}

/** Whether the window is wide enough that an [AdaptiveSheet] shows as a dialog instead of a bottom sheet. */
@Composable
fun adaptiveSheetIsWide(): Boolean =
    currentWindowAdaptiveInfoV2().windowSizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)

/**
 * On iOS the sheet's layer is lifted onto the keyboard, so inside it the IME reads zero while the home
 * indicator still reads its full inset, padding a strip of sheet above the keys. Read at layout time.
 */
internal class KeyboardLiftedSheetInsets(
    private val base: WindowInsets,
    private val screenIme: WindowInsets,
    private val sheetIme: WindowInsets,
    private val navigationBars: WindowInsets,
) : WindowInsets by base {
    override fun getBottom(density: Density): Int {
        val bottom = base.getBottom(density)
        val lifted = screenIme.getBottom(density) > 0 && sheetIme.getBottom(density) == 0
        return if (lifted) (bottom - navigationBars.getBottom(density)).coerceAtLeast(0) else bottom
    }
}
