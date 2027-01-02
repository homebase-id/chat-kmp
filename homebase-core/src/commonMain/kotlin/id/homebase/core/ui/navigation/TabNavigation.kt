package id.homebase.core.ui.navigation

import androidx.navigation.FloatingWindow
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute

// Every app is a tab, with or without a bar item: each keeps its place, and Back from any goes to Chats.
private val apps: List<Route> = AppLink.entries.filter { it != AppLink.Settings }.map { it.route }

internal fun NavDestination?.isTopLevelRoute(): Boolean = this != null && apps.any { hasRoute(it::class) }

internal fun List<NavBackStackEntry>.currentTabRoot(): NavBackStackEntry? = lastOrNull { it.destination.isTopLevelRoute() }

internal fun NavController.openApp(app: Route) {
    // Navigating to the app on screen would swap in a copy of its entry, restarting its collectors and gate.
    if (currentBackStackEntry?.destination?.hasRoute(app::class) == true) return
    // Whatever was pushed over the app being left (Settings, a pane) is not part of its saved stack:
    // restoring it would bring it back the next time the app opens.
    currentBackStack.value.currentTabRoot()?.let { popBackStack(it.destination.id, inclusive = false) }
    navigate(app) {
        popUpTo(Route.ChatList) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/** Leaves the screen under any open pane. */
internal fun NavController.closePanes() {
    while (currentBackStackEntry?.destination is FloatingWindow && popBackStack()) { }
}

// A share from another app opens its composer over [app]; one started in the app, over the screen it came from.
internal fun NavController.openComposer(app: Route, composer: Route, overCurrent: Boolean) {
    if (!overCurrent) openApp(app)
    navigate(composer)
}

// An app without a bar item lights Apps, where it is launched from.
internal fun List<TopLevelRoute>.selectedFor(tabRoot: NavDestination?): TopLevelRoute? =
    if (tabRoot == null) null
    else firstOrNull { tabRoot.hasRoute(it.route::class) } ?: TopLevelRoute.Apps
