package id.homebase.core.util

import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.window.core.layout.WindowSizeClass

// Both the navigation rail and the list/detail scaffolds must read this same gate —
// if they diverge a tablet gets a rail beside a stretched single column.
@Composable
fun isExpandedLayout(): Boolean = currentWindowAdaptiveInfoV2().windowSizeClass.isTwoPane()

@Composable
fun usesNavigationRail(): Boolean = currentWindowAdaptiveInfoV2().windowSizeClass.usesNavigationRail(isDesktopOrWeb())

// Desktop and web keep the rail at any width: a phone bar has no room for every app and its badge.
internal fun WindowSizeClass.usesNavigationRail(desktopOrWeb: Boolean): Boolean = desktopOrWeb || isTwoPane()

@Composable
fun isCompactHeight(): Boolean = !currentWindowAdaptiveInfoV2().windowSizeClass.isTallEnough()

private fun WindowSizeClass.isTallEnough(): Boolean = isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)

// A landscape phone is wide enough but compact in height, so it keeps the phone layout.
internal fun WindowSizeClass.isTwoPane(): Boolean =
    isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND) && isTallEnough()

/** Composer emoji and attachment pickers open as popovers instead of the docked keyboard panel. */
@Composable
fun usesComposerPopovers(): Boolean = usesPointerUx() && isExpandedLayout()
