package id.homebase.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalSystemBarIcons = staticCompositionLocalOf<MutableState<Boolean?>?> { null }

/** While composed, draws the system bars' icons [dark] (for a light ground) or light instead of the theme's; null leaves them to the theme. */
@Composable
fun SystemBarIcons(dark: Boolean?) {
    val icons = LocalSystemBarIcons.current ?: return
    DisposableEffect(icons, dark) {
        icons.value = dark
        onDispose { icons.value = null }
    }
}
