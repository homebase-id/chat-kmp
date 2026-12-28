package id.homebase.core.ui

import androidx.compose.runtime.Composable

/**
 * While composed, draws the system bars' icons [dark] (for a light ground) or light, and gives the theme's back when it
 * leaves or [dark] is null. For a screen whose own colour runs behind the bars.
 *
 * - Android: the status and navigation bar icons of the activity's window.
 * - iOS: the status bar; the app's own light or dark appearance stays as it is.
 * - Desktop and web: no system bars, so nothing.
 */
@Composable
expect fun SystemBarIcons(dark: Boolean?)
