package id.homebase.core.config

import id.homebase.api.youauth.DrivePermission
import kotlin.test.Test
import kotlin.test.assertEquals

class PermissionRequesterTest {

    private val everyRequest = listOf(
        getPermissionExtensionConfig(),
        getFeedPermissionExtensionConfig(),
        getMomentsPermissionExtensionConfig(),
        getStickerPermissionExtensionConfig(),
        getCirclePermissionExtensionConfig(),
        getVaultPermissionExtensionConfig(),
        getEmailPermissionExtensionConfig(),
        getFilesyncPermissionExtensionConfig(),
        getPhotobasePermissionExtensionConfig(),
        getWebDropPermissionExtensionConfig(),
        getFeedAppPermissionExtensionConfig(),
        getLocationPermissionExtensionConfig(),
        getLocationAppPermissionExtensionConfig(),
    )

    private val chatsRequests = everyRequest.filter { it.appId == AppConfig.APP_ID }

    @Test
    fun everyMiniAppAnswersOnlyToItsOwnReturn() {
        val requesters = everyRequest.map { it.requester }
        assertEquals(requesters.size, requesters.toSet().size, "requesters must be unique: $requesters")
    }

    @Test
    fun circleCreationNeedsTheProfileDriveStorageKey() {
        val drive = getCirclePermissionExtensionConfig().drives.single()
        assertEquals(true, drive.requireStorageKey)
        assertEquals(listOf(DrivePermission.Read), drive.permissions)
    }

    // The mini apps' drives go with their own sign-ins: Chat's sign-in asks for none of them.
    @Test
    fun chatAsksForNoMiniAppsDrive() {
        val miniAppDrives = MINI_APPS.flatMap { miniApp -> miniApp.registration.drives.map { it.alias to miniApp.app.slug } }.toMap()
        val asked = chatsRequests.flatMap { it.drives + it.circleDrives.orEmpty() }.mapNotNull { miniAppDrives[it.alias] }
            // Chat's token still reads and writes Feed until Feed's own clients do.
            .filterNot { it == FEED_APP.slug }
        assertEquals(emptyList(), asked, "Chat's sign-in asks for these mini apps' drives")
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
            assertEquals(emptyList(), registered.filterNot { it in routed }, "${miniApp.app.slug}'s drives its sign-in doesn't carry")
            assertEquals(miniApp.app.id.toHexString(), miniApp.registration.appId, miniApp.app.slug)
        }
    }
}
