package id.homebase.core.ui.navigation

import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.chat.miniapp.MiniAppScreens
import id.homebase.chat.profilecard.LocalOpenProfileCard
import id.homebase.chat.profilecard.ProfileCardDescriptor
import id.homebase.core.image.HomebaseImageData

/** [navController]'s NavHost goes in here so its destinations can share elements (see LocalSharedTransitionScope) and its mini apps' screens are known ([gateOf]). */
@Composable
internal fun SharedTransitionHost(
    navController: NavController,
    modifier: Modifier = Modifier,
    gateOf: (NavBackStackEntry) -> MiniAppGate? = { null },
    openProfileCard: ((odinId: String, sent: ProfileCardDescriptor, picture: HomebaseImageData?) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    MiniAppScreens(navController, gateOf) {
        val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
        val coordinatesOf = remember { { coordinates[0] } }
        SharedTransitionLayout(modifier = modifier.onGloballyPositioned { coordinates[0] = it }) {
            CompositionLocalProvider(LocalSharedTransitionScope provides this, LocalSharedTransitionCoordinates provides coordinatesOf, LocalOpenProfileCard provides openProfileCard, content = content)
            BlockTouchesWhileBackSlides(navController)
        }
    }
}

// While a screen below comes back (Back, or switching to Chats) both screens take taps, the leaving one on top.
@Composable
private fun BlockTouchesWhileBackSlides(navController: NavController) {
    val stack by navController.currentBackStack.collectAsStateWithLifecycle()
    val before = remember { arrayOf(emptyList<NavBackStackEntry>()) }
    SideEffect { before[0] = stack }
    val top = stack.lastOrNull() ?: return
    val wentBack = remember(top) { top in before[0].dropLast(1) }
    if (!wentBack) return
    val host by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val screen by top.lifecycle.currentStateAsState()
    // Navigation holds the top screen below RESUMED until its slide ends; the host's own state caps it otherwise.
    if (screen >= minOf(host, Lifecycle.State.RESUMED)) return
    Box(
        Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
        },
    )
}
