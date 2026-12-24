package id.homebase.core.ui.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import id.homebase.core.ui.theme.Dimens
import id.homebase.core.util.isDesktopOrWeb
import id.homebase.core.util.isExpandedLayout
import id.homebase.core.widget.WithTooltip
import id.homebase.resources.MR
import id.homebase.resources.close
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.stringResource

/** False while a floating pane's enter animation runs: a pane is a dialog entry, RESUMED before its own animation ends. */
internal val LocalPaneEntered = compositionLocalOf<State<Boolean>> { mutableStateOf(true) }

/** Whether a floating pane's content fills the window, as a check read in the pane's own frame; null where the pane isn't floating. */
internal val LocalPaneFullWindow = compositionLocalOf<MutableState<() -> Boolean>?> { null }

/** Asked before a floating pane closes on Escape or an outside click; true means the content took the close over (to confirm a discard). */
internal val LocalPaneCloseGuard = compositionLocalOf<MutableState<() -> Boolean>?> { null }

/** Closes the pane it is read in, with the exit animation Escape gets; skips [LocalPaneCloseGuard]. On phones it is the route's onDismiss. */
internal val LocalPaneClose = staticCompositionLocalOf<() -> Unit> { error("LocalPaneClose read outside a paneDestination") }

/** Height of the window's title-bar strip the app draws under (macOS traffic lights); 0 where the OS keeps its own title bar. */
internal val LocalWindowTopInset = compositionLocalOf { 0.dp }

private val PaneMaxWidth = 980.dp
private val PaneMaxHeight = 800.dp
private const val PaneWidthFraction = 0.92f
private const val PaneHeightFraction = 0.9f
private const val DialogMaxHeightFraction = 0.85f

/**
 * Registers [T] as a dialog destination on desktop/web — which is what keeps the screen underneath
 * mounted and visible — and as an ordinary full-screen destination everywhere else.
 *
 * Gated on the platform, not the window width, because `NavHost` rebuilds its graph when the
 * builder lambda changes and that resets the back stack; width is decided inside
 * [FloatingPaneContainer], which falls back to [content] below the expanded breakpoint.
 *
 * [paneContent] defaults to [content]; pass it only when the floating form needs a different
 * layout (as settings does, which turns its list of sub-pages into a sidebar).
 *
 * [dialogWidth] floats a dialog of that width, as tall as its content, instead of the large pane.
 *
 * Escape always asks [LocalPaneCloseGuard] first; [confirmsClose] turns off the dialog layer's own
 * dismissal, which would bypass it, so the outside click asks too.
 *
 * Every stacked pane adds a platform scrim (`Color.Black` @ 0.6, not settable from commonMain), so
 * a pane that can reach itself must replace rather than push — otherwise repeated drill-down walks
 * the backdrop to black. A route pushed from a pane must be a pane too: navigating to an ordinary
 * `composable` pops every pane above it (Navigation closes floating destinations first).
 */
internal inline fun <reified T : Any> NavGraphBuilder.paneDestination(
    noinline onDismiss: () -> Unit,
    noinline paneContent: (@Composable () -> Unit)? = null,
    confirmsClose: Boolean = false,
    dialogWidth: Dp? = null,
    noinline enterTransition: (AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition?)? = null,
    noinline popExitTransition: (AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition?)? = null,
    noinline content: @Composable (NavBackStackEntry) -> Unit,
) {
    if (isDesktopOrWeb()) {
        dialog<T>(
            dialogProperties = DialogProperties(
                dismissOnBackPress = !confirmsClose,
                dismissOnClickOutside = !confirmsClose,
                usePlatformDefaultWidth = false,
            ),
        ) { entry ->
            FloatingPaneContainer(
                onDismiss = onDismiss,
                paneContent = paneContent ?: { content(entry) },
                content = { content(entry) },
                confirmsClose = confirmsClose,
                dialogWidth = dialogWidth,
            )
        }
    } else {
        composable<T>(enterTransition = enterTransition, popExitTransition = popExitTransition) { entry ->
            CompositionLocalProvider(
                LocalNavAnimatedVisibilityScope provides this,
                LocalPaneClose provides onDismiss,
            ) { content(entry) }
        }
    }
}

@Composable
internal fun FloatingPaneContainer(
    onDismiss: () -> Unit,
    paneContent: @Composable () -> Unit,
    content: @Composable () -> Unit,
    confirmsClose: Boolean = false,
    dialogWidth: Dp? = null,
) {
    val windowExpanded = isExpandedLayout()
    val fullWindow = remember { mutableStateOf({ false }) }
    val closeGuard = remember { mutableStateOf({ false }) }
    val floating = windowExpanded && !fullWindow.value()
    val focusRequester = remember { FocusRequester() }
    var dismissRequested by remember { mutableStateOf(false) }
    val close = remember { { dismissRequested = true } }
    val requestDismiss = { if (!dismissRequested && !closeGuard.value()) close() }
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    LaunchedEffect(focusRequester) { focusRequester.requestFocus() }

    // Sizing the surface (rather than a full-bleed wrapper) is what leaves a margin the dialog
    // layer can report as an outside click; a fillMaxSize child would swallow the scrim tap.
    // widthIn must stay OUTSIDE fillMaxWidth: fill reports its own size upward, so an inner
    // widthIn constrains the child and is then ignored. The fraction is what leaves the margin.
    val sizing = when {
        // A pane only floats at the expanded width, which always leaves a margin beside dialogWidth.
        floating && dialogWidth != null -> Modifier.width(dialogWidth).layout { measurable, constraints ->
            val maxHeight = (constraints.maxHeight * DialogMaxHeightFraction).toInt()
            val placeable = measurable.measure(constraints.copy(maxHeight = maxHeight))
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
        floating -> Modifier
            .widthIn(max = PaneMaxWidth)
            .fillMaxWidth(PaneWidthFraction)
            .heightIn(max = PaneMaxHeight)
            .fillMaxHeight(PaneHeightFraction)
        else -> Modifier.fillMaxSize()
    }

    val appear = remember { MutableTransitionState(false).apply { targetState = true } }
    val entered = remember { derivedStateOf { appear.isIdle && appear.currentState } }
    LaunchedEffect(dismissRequested) {
        if (!dismissRequested) return@LaunchedEffect
        appear.targetState = false
        snapshotFlow { appear.isIdle && !appear.currentState }.first { it }
        currentOnDismiss()
    }
    val motion = MaterialTheme.motionScheme
    Box(if (confirmsClose) Modifier.fillMaxSize() else Modifier, contentAlignment = Alignment.Center) {
        // A sibling behind the Surface, not its parent: the Surface then blocks taps inside it, and no focus stop is added.
        if (confirmsClose) {
            Spacer(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { requestDismiss() } })
        }
        AnimatedVisibility(
            visibleState = appear,
            enter = if (windowExpanded) {
                scaleIn(motion.fastSpatialSpec(), initialScale = 0.9f) + fadeIn(motion.defaultEffectsSpec())
            } else {
                EnterTransition.None
            },
            exit = if (windowExpanded) {
                scaleOut(motion.fastSpatialSpec(), targetScale = 0.9f) + fadeOut(motion.defaultEffectsSpec())
            } else {
                ExitTransition.None
            },
        ) {
            Surface(
                modifier = sizing
                    .focusRequester(focusRequester)
                    .focusable()
                    .onPreviewKeyEvent { dismissRequested }
                    // Bubbling, not preview: a focused child that uses Escape (a suggestion list) claims it first.
                    .onKeyEvent { event ->
                        if (event.key == Key.Escape && event.type == KeyEventType.KeyDown) {
                            requestDismiss()
                            true
                        } else {
                            false
                        }
                    },
                shape = if (floating) MaterialTheme.shapes.extraLarge else RectangleShape,
                color = if (floating) {
                    MaterialTheme.colorScheme.surface
                } else {
                    MaterialTheme.colorScheme.background
                },
                // No tonal elevation: it tints only the pane's surface-coloured Surfaces (Scaffolds), not rows that paint the colour.
                shadowElevation = if (floating) 6.dp else 0.dp,
            ) {
                CompositionLocalProvider(
                    LocalPaneEntered provides entered,
                    LocalPaneFullWindow provides fullWindow.takeIf { windowExpanded },
                    LocalPaneCloseGuard provides closeGuard,
                    LocalPaneClose provides close,
                ) {
                    Box(Modifier.padding(top = if (floating) 0.dp else LocalWindowTopInset.current)) {
                        if (windowExpanded) paneContent() else content()
                        // Input during the exit would act on a pane already on its way out (post, navigate, then get popped).
                        if (dismissRequested) {
                            Spacer(Modifier.matchParentSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } })
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PaneHeader(title: String, onDismiss: () -> Unit, enabled: Boolean = true) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = Dimens.Spacing.gutter,
                    end = Dimens.Spacing.item,
                    top = Dimens.Spacing.item,
                    bottom = Dimens.Spacing.item,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            val closeLabel = stringResource(MR.string.close)
            WithTooltip(closeLabel) {
                IconButton(onClick = onDismiss, enabled = enabled) {
                    Icon(imageVector = Icons.Default.Close, contentDescription = closeLabel)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
