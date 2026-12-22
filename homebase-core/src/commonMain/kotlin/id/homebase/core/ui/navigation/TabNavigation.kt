package id.homebase.core.ui.navigation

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
    val below = currentBackStack.value
    navigate(app) {
        popUpTo(Route.ChatList) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    currentBackStackEntry?.takeIf { it in below }?.savedStateHandle?.set(OPENED_AS_APP, true)
}

internal const val OPENED_AS_APP = "openedAsApp"

// A share from another app opens its composer over [app]; one started in the app, over the screen it came from.
internal fun NavController.openComposer(app: Route, composer: Route, overCurrent: Boolean) {
    if (!overCurrent) openApp(app)
    navigate(composer)
}

// Back to whatever the composer opened over: Moments, or the screen an in-app share came from.
internal fun NavController.closeMomentComposer() = popBackStack<Route.MomentCompose>(inclusive = true)
