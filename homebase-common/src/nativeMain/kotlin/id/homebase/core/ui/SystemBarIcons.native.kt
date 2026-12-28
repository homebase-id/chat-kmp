package id.homebase.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.uikit.LocalUIViewController
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.UIKit.UITraitUserInterfaceStyle
import platform.UIKit.UIUserInterfaceStyle
import platform.UIKit.registerForTraitChanges
import platform.UIKit.unregisterForTraitChanges

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
@Composable
actual fun SystemBarIcons(dark: Boolean?) {
    val controller = LocalUIViewController.current
    DisposableEffect(controller, dark) {
        val window = controller.view.window
        val scene = window?.windowScene
        if (dark == null || window == null || scene == null) return@DisposableEffect onDispose {}
        val windowBefore = window.overrideUserInterfaceStyle
        val controllerBefore = controller.overrideUserInterfaceStyle
        // The status bar follows the window's style. The app would too, so it is held to its own, or to the phone's, which only the scene still has.
        fun holdApp() {
            controller.overrideUserInterfaceStyle =
                if (windowBefore == UIUserInterfaceStyle.UIUserInterfaceStyleUnspecified) scene.traitCollection.userInterfaceStyle else windowBefore
        }
        holdApp()
        val following = scene.registerForTraitChanges(listOf(UITraitUserInterfaceStyle.`class`()), withHandler = { _, _ -> holdApp() })
        window.overrideUserInterfaceStyle =
            if (dark) UIUserInterfaceStyle.UIUserInterfaceStyleLight else UIUserInterfaceStyle.UIUserInterfaceStyleDark
        onDispose {
            scene.unregisterForTraitChanges(following)
            window.overrideUserInterfaceStyle = windowBefore
            controller.overrideUserInterfaceStyle = controllerBefore
        }
    }
}
