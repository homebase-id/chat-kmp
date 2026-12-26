package id.homebase.core.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import id.homebase.api.youauth.HomebaseApp
import id.homebase.core.config.EMAIL_APP
import id.homebase.core.config.FEED_APP
import id.homebase.core.config.LOCATION_APP
import id.homebase.core.config.VAULT_APP
import id.homebase.core.photobase.PhotobaseProtocol

/** A screen of an app with no gate around it opens the app's drives here; one behind its gate, when the gate starts. */
@Composable
internal fun OpenAppDrives(navController: NavController, isAuthenticated: Boolean, open: (HomebaseApp) -> Unit) {
    LaunchedEffect(navController, isAuthenticated) {
        if (isAuthenticated) navController.currentBackStack.collect { stack -> stack.mapNotNull { it.destination.app() }.toSet().forEach(open) }
    }
}

private fun NavDestination.app(): HomebaseApp? = appsOfScreens.entries.firstOrNull { (_, routes) -> routes.any { hasRoute(it) } }?.key

private val appsOfScreens = mapOf(
    FEED_APP to listOf(Route.PostDetail::class, Route.PostCompose::class, Route.Following::class),
    VAULT_APP to listOf(Route.VaultEntryDetail::class, Route.VaultNoteEditor::class),
    LOCATION_APP to listOf(
        Route.LocationEmergency::class, Route.LocationEmergencyContactAdd::class, Route.LocationFindDevice::class,
        Route.LocationHistory::class, Route.LocationHistoryOverview::class, Route.LocationLive::class, Route.LocationLiveSharing::class,
        Route.LocationPeerHistory::class, Route.LocationSettings::class, Route.LocationShare::class,
    ),
    EMAIL_APP to listOf(Route.EmailModeSwitch::class, Route.EmailSecrets::class, Route.EmailThunderbirdSetup::class),
    PhotobaseProtocol.App to listOf(
        Route.PhotoBackupKeepOpen::class, Route.PhotoBackupStatus::class, Route.PhotoGalleryView::class,
        Route.PhotoLibrary::class, Route.PhotoMomentAlbums::class,
    ),
)
