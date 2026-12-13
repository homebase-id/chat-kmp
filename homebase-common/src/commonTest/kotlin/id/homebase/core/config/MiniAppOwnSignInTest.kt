package id.homebase.core.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Every mini app reads and writes its drives on its own sign-in: Chat asking for one again would bring back the borrowing.
class MiniAppOwnSignInTest {

    private val chatsRequests = listOf(
        getPermissionExtensionConfig(),
        getFeedPermissionExtensionConfig(),
        getMomentsPermissionExtensionConfig(),
        getStickerPermissionExtensionConfig(),
        getCirclePermissionExtensionConfig(),
    )

    @Test
    fun chatAsksForNoMiniAppsDrive() {
        assertTrue(chatsRequests.all { it.appId == AppConfig.APP_ID })
        val miniAppDrives = MINI_APPS.flatMap { miniApp -> miniApp.registration.drives.map { it.alias to miniApp.app.slug } }.toMap()
        val asked = chatsRequests.flatMap { it.drives + it.circleDrives.orEmpty() }.mapNotNull { miniAppDrives[it.alias] }
        assertEquals(emptyList(), asked, "Chat's sign-in asks for these mini apps' drives")
    }

    @Test
    fun everyMiniAppsDriveGoesWithItsOwnSignIn() {
        for (miniApp in MINI_APPS) {
            val routed = miniApp.app.drives.map { it.alias.toString() }.toSet()
            val registered = miniApp.registration.drives.map { it.alias }
            assertEquals(emptyList(), registered.filterNot { it in routed }, "${miniApp.app.slug}'s drives its sign-in doesn't carry")
            assertEquals(miniApp.app.id.toHexString(), miniApp.registration.appId.replace("-", ""), miniApp.app.slug)
        }
    }

    @Test
    fun everyMiniAppAsksOnlyUnderItsOwnAppId() {
        val ownRequests = mapOf(
            VAULT_MINI_APP to getVaultPermissionExtensionConfig(),
            EMAIL_MINI_APP to getEmailPermissionExtensionConfig(),
            FILESYNC_MINI_APP to getFilesyncPermissionExtensionConfig(),
            PHOTOS_MINI_APP to getPhotobasePermissionExtensionConfig(),
            WEBDROP_MINI_APP to getWebDropPermissionExtensionConfig(),
            LOCATION_MINI_APP to getLocationPermissionExtensionConfig(),
        )
        assertEquals(MINI_APPS.toSet(), ownRequests.keys)
        for ((miniApp, request) in ownRequests) assertEquals(miniApp.registration.appId, request.appId, miniApp.app.slug)
    }
}
