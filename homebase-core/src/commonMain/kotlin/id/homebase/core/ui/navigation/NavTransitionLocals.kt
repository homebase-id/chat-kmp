package id.homebase.core.ui.navigation

import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.chat.miniapp.MiniAppScreens
import id.homebase.chat.profilecard.LocalOpenProfileCard

/**
 * [navController]'s NavHost goes in here so its destinations can share elements (see LocalSharedTransitionScope), its mini
 * apps' screens are known ([gateOf]) and a card in a chat opens in the app ([openProfileCard]).
 */
@Composable
internal fun SharedTransitionHost(
    navController: NavController,
    modifier: Modifier = Modifier,
    gateOf: (NavBackStackEntry) -> MiniAppGate? = { null },
    openProfileCard: ((odinId: String) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    MiniAppScreens(navController, gateOf) {
        SharedTransitionLayout(modifier = modifier) {
            CompositionLocalProvider(LocalSharedTransitionScope provides this, LocalOpenProfileCard provides openProfileCard, content = content)
        }
    }
}
