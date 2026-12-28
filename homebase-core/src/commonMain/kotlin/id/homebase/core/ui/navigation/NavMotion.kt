@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package id.homebase.core.ui.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute

/**
 * Screen transitions for a forward navigation ([push]/[pushExit]) and a back navigation ([pop]/[popExit]),
 * built from the caller's [MotionScheme]. Each call returns a fresh transition and has no side effects.
 * Android uses a short shared-axis slide, iOS a full-width UIKit-style slide, desktop and web a fade-through.
 */
internal expect object PlatformNavMotion {
    fun push(scheme: MotionScheme): EnterTransition
    fun pushExit(scheme: MotionScheme): ExitTransition
    fun pop(scheme: MotionScheme): EnterTransition
    fun popExit(scheme: MotionScheme): ExitTransition
}

internal enum class RouteMotion { Push, Tab, Modal, Fade, Over, Redirect }


// Pages a top-level screen's own sidebar switches between: on a wide window the rail stays beside them.
internal fun NavDestination?.isSidebarPlace(): Boolean {
    return this?.hasRoute(Route.FilesyncRecent::class) == true ||
            this?.hasRoute(Route.FilesyncTrash::class) == true
}

internal fun NavDestination.routeMotion(wide: Boolean): RouteMotion = when {
    isTopLevelRoute() -> RouteMotion.Tab
    // Its sidebar is a shared element that stays put on a wide window; only the content fades.
    wide && isSidebarPlace() -> RouteMotion.Fade
    hasRoute(Route.VaultNoteEditor::class) ||
            hasRoute(Route.Crop::class) ||
            hasRoute(Route.Draw::class) -> RouteMotion.Modal
    // Splash and login are not a step in the hierarchy; the card editor redraws the card it opens from, and a
    // chat's moments grow out of the chat's thumbnail.
    hasRoute(Route.AppLoading::class) ||
            hasRoute(Route.Login::class) ||
            hasRoute(Route.ProfileCardEditor::class) ||
            hasRoute(Route.ChatMoments::class) -> RouteMotion.Fade
    // A moment grows out of its Timeline card over the Timeline, which stays put: fading it out bares the window.
    hasRoute(Route.ChatMomentDetail::class) -> RouteMotion.Over
    // A sent card grows out of its picture in the chat.
    hasRoute(Route.ProfileCardViewer::class) -> RouteMotion.Over
    hasRoute(Route.VaultEntryDetail::class) -> RouteMotion.Redirect
    else -> RouteMotion.Push
}

internal fun fadeThroughIn(scheme: MotionScheme): EnterTransition =
    fadeIn(scheme.defaultEffectsSpec()) + scaleIn(scheme.defaultSpatialSpec(), initialScale = 0.92f)

internal fun fadeThroughOut(scheme: MotionScheme): ExitTransition = fadeOut(scheme.fastEffectsSpec())

// The card viewer/editor render inside CardExpressiveTheme (MotionScheme.expressive()); match their
// route transition to that instead of the app's ambient (standard) scheme.
private fun NavDestination?.isCardRoute(): Boolean =
    this?.hasRoute(Route.ProfileCard::class) == true || this?.hasRoute(Route.ProfileCardEditor::class) == true

private fun cardAwareScheme(scheme: MotionScheme, destination: NavDestination?): MotionScheme =
    if (destination.isCardRoute()) MotionScheme.expressive() else scheme

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.navEnter(scheme: MotionScheme, wide: Boolean): EnterTransition {
    val effective = cardAwareScheme(scheme, targetState.destination)
    return when (targetState.destination.routeMotion(wide)) {
        RouteMotion.Push -> PlatformNavMotion.push(effective)
        RouteMotion.Tab -> fadeThroughIn(effective)
        // Effects springs don't overshoot; a spatial one would pull a full-height slide past its edge.
        RouteMotion.Modal -> slideInVertically(effective.slowEffectsSpec()) { it } + fadeIn(effective.defaultEffectsSpec())
        RouteMotion.Fade, RouteMotion.Over -> fadeIn(effective.defaultEffectsSpec())
        RouteMotion.Redirect -> EnterTransition.None
    }
}

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.navExit(scheme: MotionScheme, wide: Boolean): ExitTransition {
    val effective = cardAwareScheme(scheme, targetState.destination)
    return when (targetState.destination.routeMotion(wide)) {
        RouteMotion.Push -> PlatformNavMotion.pushExit(effective)
        RouteMotion.Tab -> fadeThroughOut(effective)
        RouteMotion.Modal, RouteMotion.Over -> ExitTransition.KeepUntilTransitionsFinished
        RouteMotion.Fade -> fadeOut(effective.fastEffectsSpec())
        RouteMotion.Redirect -> ExitTransition.KeepUntilTransitionsFinished
    }
}

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.navPopEnter(scheme: MotionScheme, wide: Boolean): EnterTransition {
    val effective = cardAwareScheme(scheme, initialState.destination)
    return when (initialState.destination.routeMotion(wide)) {
        RouteMotion.Push -> PlatformNavMotion.pop(effective)
        RouteMotion.Tab -> fadeThroughIn(effective)
        RouteMotion.Modal, RouteMotion.Over -> EnterTransition.None
        RouteMotion.Fade -> fadeIn(effective.defaultEffectsSpec())
        RouteMotion.Redirect -> EnterTransition.None
    }
}

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.navPopExit(scheme: MotionScheme, wide: Boolean): ExitTransition {
    val effective = cardAwareScheme(scheme, initialState.destination)
    return when (initialState.destination.routeMotion(wide)) {
        RouteMotion.Push -> PlatformNavMotion.popExit(effective)
        RouteMotion.Tab -> fadeThroughOut(effective)
        RouteMotion.Modal ->
            slideOutVertically(effective.defaultEffectsSpec()) { it } + fadeOut(effective.slowEffectsSpec())
        RouteMotion.Fade -> fadeOut(effective.fastEffectsSpec())
        // A chat shows its messages a few frames after it returns; a faster fade is over before the picture has its bubble to go back to.
        RouteMotion.Over -> fadeOut(if (initialState.destination.hasRoute(Route.ProfileCardViewer::class)) effective.slowEffectsSpec() else effective.fastEffectsSpec())
        RouteMotion.Redirect -> ExitTransition.None
    }
}
