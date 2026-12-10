package id.homebase.core.config

import id.homebase.api.browser.LocalCallbackServer
import id.homebase.api.client.HttpClientProvider
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.EccKeySize
import id.homebase.api.crypto.generateEccKeyPair
import id.homebase.api.crypto.publicKeyToJwkBase64Url
import id.homebase.api.decodeUrl
import id.homebase.api.generateUuidBytes
import id.homebase.api.generateUuidString
import id.homebase.api.youauth.AppAuthorizationParams
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.ClientType
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.api.youauth.YouAuthProvider
import id.homebase.api.youauth.YouAuthorizationParams
import id.homebase.core.filesync.FilesyncProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.io.encoding.Base64
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/**
 * One real sign-in against a dev server that knows `also_apps` (odin-core #2306): the request the app sends, the owner's
 * consent in a browser, and each app's token opened and used as that app. Set ALSO_APPS_IDENTITY to the identity and
 * ALSO_APPS_URL_FILE to where the authorize URL goes; then open that URL, sign in and press Log in.
 */
class MultiAppSignInLiveTest {

    @Test
    fun oneSignInGivesEachAppItsOwnWorkingToken() = runBlocking<Unit> {
        val identity = OdinId(System.getenv("ALSO_APPS_IDENTITY") ?: return@runBlocking println("ALSO_APPS_IDENTITY not set: skipped"))
        val urlFile = File(checkNotNull(System.getenv("ALSO_APPS_URL_FILE")) { "ALSO_APPS_URL_FILE not set" })
        // Empty: the request a released app sends, with no other apps.
        val apps = (System.getenv("ALSO_APPS") ?: "${FilesyncProtocol.AppSlug},$LOCATION_APP_SLUG").split(",").filter { it.isNotBlank() }

        val password = SecureByteArray(generateUuidBytes())
        val keyPair = generateEccKeyPair(password, EccKeySize.P384, 1)
        val callback = CompletableDeferred<String>()
        val port = LocalCallbackServer.start({ callback.complete(it) })
        try {
            val redirect = "http://localhost:$port/authorization-code-callback"
            val request = YouAuthorizationParams(
                clientId = AppConfig.APP_SLUG,
                clientType = ClientType.app,
                clientInfo = "also_apps live test",
                publicKey = publicKeyToJwkBase64Url(keyPair.publicKey),
                permissionRequest = AppAuthorizationParams.create(
                    appName = AppConfig.APP_NAME, appId = AppConfig.APP_ID, appSlug = AppConfig.APP_SLUG,
                    friendlyName = "also_apps live test", drives = targetDriveAccessRequest,
                    permissions = appPermissions.map { it.value }, circleDrives = circleDriveTargetRequest, returnUrl = redirect,
                ).toJson(),
                state = generateUuidString(),
                redirectUri = redirect,
                zkAppKey = true,
                alsoApps = apps,
            )
            urlFile.writeText("https://$identity/api/v2/youauth/authorize?" + request.toQueryString())
            println("authorize URL written to $urlFile")

            val url = withTimeout(10.minutes) { callback.await() }
            val params = url.substringAfter("?").split("&").associate { it.substringBefore("=") to decodeUrl(it.substringAfter("=", "")) }
            val http = HttpClientProvider.create()
            val result = YouAuthProvider(http, identity).finalizeAuthentication(
                identity, keyPair, password, checkNotNull(params["public_key"]), checkNotNull(params["salt"]),
            )
            val chat = CredentialsManager().apply {
                setActiveCredentials(ApiCredentials.create(identity, result.clientAuthToken, SecureByteArray(Base64.decode(result.sharedSecret))))
            }
            val chatDrives = SecurityContextProvider(http, chat).readSecurityContext().permissionContext.permissionGroups.flatMap { it.driveGrants.orEmpty() }.size
            println("chat: token works, app key ${result.zkAppKey?.size} bytes, $chatDrives drive grants")
            assertTrue(chatDrives > 0, "chat's token reaches no drive")
            if (apps.isEmpty()) {
                assertNull(result.apps, "a sign-in naming no other apps got answers for some")
                return@runBlocking println("no other apps asked, none answered")
            }

            val answers = assertNotNull(result.apps, "the server answered no apps")
            assertEquals(apps, answers.map { it.clientId })
            answers.forEach { answer ->
                val signIn = answer.result ?: return@forEach println("${answer.clientId}: ${answer.error}")
                val session = AppSession(answer.clientId).also { it.store = InMemory() }
                session.save(signIn)
                val context = SecurityContextProvider(http, session.credentials).readSecurityContext()
                val drives = context.permissionContext.permissionGroups.flatMap { it.driveGrants.orEmpty() }.map { it.permissionedDrive.drive.alias }
                val keys = context.permissionContext.permissionGroups.flatMap { it.permissionSet?.keys.orEmpty() }
                println("${answer.clientId}: token works, app key ${session.appKey?.size} bytes, drives $drives, permission keys $keys")
                assertTrue(drives.isNotEmpty(), "${answer.clientId}'s token reaches no drive")
            }
        } finally {
            LocalCallbackServer.stop()
        }
    }

    private class InMemory : AppSession.Store {
        private val stored = mutableMapOf<String, String>()
        override fun get(key: String) = stored[key]
        override fun put(key: String, value: String) { stored[key] = value }
        override fun remove(key: String) { stored.remove(key) }
    }
}
