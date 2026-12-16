package id.homebase.core.ui.navigation

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute

// Every app is a tab, with or without a bar item: each keeps its place, and Back from any goes to Chats.
private val apps: List<Route> = AppLink.entries.filter { it != AppLink.Settings }.map { it.route }

internal fun List<NavBackStackEntry>.currentTabRoot(tabs: List<Route> = apps): NavBackStackEntry? =
    lastOrNull { entry -> tabs.any { entry.destination.hasRoute(it::class) } }

internal fun NavController.openApp(app: Route) {
    // Whatever was pushed over the app being left (Settings, a pane) is not part of its saved stack:
    // restoring it would bring it back the next time the app opens.
    currentBackStack.value.currentTabRoot()?.let { popBackStack(it.destination.id, inclusive = false) }
    navigate(app) {
        popUpTo(Route.ChatList) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
