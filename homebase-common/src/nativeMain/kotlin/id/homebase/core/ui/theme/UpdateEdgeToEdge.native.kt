package id.homebase.core.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.UIKit.UIApplication
import platform.UIKit.UITraitChangeObservableProtocol
import platform.UIKit.UITraitUserInterfaceStyle
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene

@Composable
internal actual fun UpdateEdgeToEdge(darkTheme: Boolean, followsSystemTheme: Boolean, darkIcons: Boolean?) {
    SideEffect {
        val style = when {
            darkIcons != null -> if (darkIcons) UIUserInterfaceStyle.UIUserInterfaceStyleLight else UIUserInterfaceStyle.UIUserInterfaceStyleDark
            followsSystemTheme -> UIUserInterfaceStyle.UIUserInterfaceStyleUnspecified
            darkTheme -> UIUserInterfaceStyle.UIUserInterfaceStyleDark
            else -> UIUserInterfaceStyle.UIUserInterfaceStyleLight
        }
        UIApplication.sharedApplication.windows.forEach {
            (it as? UIWindow)?.overrideUserInterfaceStyle = style
        }
    }
}

// isSystemInDarkTheme() follows the window's style; the scene keeps the phone's.
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
@Composable
actual fun isDeviceInDarkTheme(): Boolean {
    val scene = remember { UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>().firstOrNull() } ?: return isSystemInDarkTheme()
    fun isDark() = scene.traitCollection.userInterfaceStyle == UIUserInterfaceStyle.UIUserInterfaceStyleDark
    var dark by remember { mutableStateOf(isDark()) }
    DisposableEffect(scene) {
        dark = isDark()
        // Every scene conforms, in an extension Kotlin doesn't see.
        val traits = scene as UITraitChangeObservableProtocol
        val following = traits.registerForTraitChanges(listOf(UITraitUserInterfaceStyle.`class`()), withHandler = { _, _ -> dark = isDark() })
        onDispose { traits.unregisterForTraitChanges(following) }
    }
    return dark
}
