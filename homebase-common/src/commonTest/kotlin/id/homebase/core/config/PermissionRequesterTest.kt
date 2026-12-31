package id.homebase.core.config

import id.homebase.api.client.drives.SystemDriveConstants
import kotlin.test.Test
import kotlin.test.assertEquals

class PermissionRequesterTest {

    private val everyRequest = chatPermissionRequests() + listOf(
        getVaultPermissionExtensionConfig(),
        getEmailPermissionExtensionConfig(),
        getFilesyncPermissionExtensionConfig(),
        getPhotobasePermissionExtensionConfig(),
        getWebDropPermissionExtensionConfig(),
        getHomepagePermissionExtensionConfig(),
        getFeedAppPermissionExtensionConfig(),
        getContactsAppPermissionExtensionConfig(),
        getLocationPermissionExtensionConfig(),
    )

    @Test
    fun everyMiniAppAnswersOnlyToItsOwnReturn() {
        val requesters = everyRequest.map { it.requester }
        assertEquals(requesters.size, requesters.toSet().size, "requesters must be unique: $requesters")
    }

    @Test
    fun chatAsksForNoMiniAppsDrive() {
        val miniAppDrives = MINI_APPS.flatMap { it.app.drives }.map { it.alias }.toSet()
        assertEquals(emptySet(), drivesChatAsksFor().filter { it in miniAppDrives }.toSet(), "Chat's sign-in asks for these mini apps' drives")
    }

    // The owner console makes a missing drive that a request names, as a Server Share unless the request says otherwise.
    @Test
    fun chatAsksForItsDriveWithoutBeingAbleToMakeIt() {
        for (request in targetDriveAccessRequest + circleDriveTargetRequest) {
            assertEquals(setOf("a", "t", "p", "ts"), request.toJsonObject().keys)
        }
    }

    @Test
    fun everyOtherRequestIsAMiniAppsOwn() {
        val miniAppIds = MINI_APPS.associateBy { it.registration.appId }
        val strangers = everyRequest.filter { it.appId != AppConfig.APP_ID && it.appId !in miniAppIds }.map { it.requester }
        assertEquals(emptyList(), strangers, "asked under an app id that's neither Chat's nor a mini app's")
        assertEquals(MINI_APPS.toSet(), everyRequest.mapNotNull { miniAppIds[it.appId] }.toSet(), "a mini app with no request of its own")
    }

    // A drive missing from its app's HomebaseApp would fall back to Chat's sign-in.
    @Test
    fun everyMiniAppsDriveGoesWithItsOwnSignIn() {
        for (miniApp in MINI_APPS) {
            val routed = miniApp.app.drives.map { it.alias.toString() }.toSet()
            val registered = miniApp.registration.drives.map { it.alias }
            // The home page's drive is read by anyone: the card reads it on Chat's sign-in, and Homepage's own screen on Homepage's.
            val publicToAll = if (miniApp == HOMEPAGE_MINI_APP) setOf(SystemDriveConstants.homePageConfigDrive.alias.toString()) else emptySet()
            assertEquals(publicToAll, registered.filterNot { it in routed }.toSet(), "${miniApp.app.slug}'s drives its sign-in doesn't carry")
            assertEquals(miniApp.app.id.toHexString(), miniApp.registration.appId, miniApp.app.slug)
        }
    }
}
