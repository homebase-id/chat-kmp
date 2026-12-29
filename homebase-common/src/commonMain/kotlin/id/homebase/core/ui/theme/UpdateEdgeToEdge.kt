package id.homebase.core.ui.theme

import androidx.compose.runtime.Composable

/**
 * Keeps the platform system chrome in sync with the app theme. Android re-applies
 * transparent edge-to-edge bars with icon contrast matching [darkTheme]; iOS
 * overrides the window's interface style so the status bar follows a forced
 * Light/Dark preference. [followsSystemTheme] must be true when the user picked
 * "System": iOS then clears the override — pinning a concrete style there would
 * freeze the trait collection and stop isSystemInDarkTheme() from tracking the
 * OS setting. [darkIcons] is a screen's own choice of bar icons over the theme's;
 * the app stays light or dark by [isDeviceInDarkTheme]. Desktop/Web have no app-managed system chrome and no-op.
 */
@Composable
internal expect fun UpdateEdgeToEdge(darkTheme: Boolean, followsSystemTheme: Boolean, darkIcons: Boolean?)

/** Whether the phone or computer itself is dark, also while a [SystemBarIcons][id.homebase.core.ui.SystemBarIcons] on iOS has the app's window say otherwise. */
@Composable
expect fun isDeviceInDarkTheme(): Boolean
