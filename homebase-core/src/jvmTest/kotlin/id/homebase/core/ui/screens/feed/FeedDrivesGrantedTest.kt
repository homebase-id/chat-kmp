package id.homebase.core.ui.screens.feed

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.chat.conversationlist.installedOnOwnSignIn
import id.homebase.core.config.FEED_APP
import id.homebase.core.config.feedAppRegistration
import id.homebase.core.config.getFeedAppPermissionExtensionConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FeedDrivesGrantedTest {
    private var feedDrives = FEED_APP.drives
    private val engine = MockEngine {
        val grants = feedDrives.joinToString(",") {
            """{ "permissionedDrive": { "drive": { "alias": "${it.alias.toHexString()}", "type": "${it.type.toHexString()}" }, "permission": "readwrite" } }"""
        }
        val keys = feedAppRegistration.permissions.joinToString(",") { it.value.toString() }
        val context = """{ "caller": { "odinId": "frodo.example.com", "securityLevel": "app" }, "permissionContext": { "permissionGroups": [ { "driveGrants": [ $grants ], "permissionSet": { "keys": [ $keys ] } } ] } }"""
        respond(context, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    }
    private val http = HttpClient(engine)
    private val feedsGrant = CredentialsManager().let { credentials ->
        runBlocking { credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.example.com"), "feed-token", SecureByteArray(ByteArray(16) { 1 }))) }
        ExtendPermissionViewModel(SecurityContextProvider(http, credentials), credentials, EventBus(), getFeedAppPermissionExtensionConfig(), autoCheck = false)
    }
    private val chatsGrant = MutableStateFlow(true)
    private val needsSetUp = MutableStateFlow(true)
    private val signedIn = MutableStateFlow(false)
    private val granted = feedDrivesGranted(chatsGrant, feedsGrant.installedOnOwnSignIn(needsSetUp, signedIn, onNeedsSetUp = {}, onUnsigned = {}))

    private fun signIn() {
        signedIn.value = true
        needsSetUp.value = false
    }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(Dispatchers.Default)

    @AfterTest
    fun tearDown() {
        feedsGrant.close()
        http.close()
        Dispatchers.resetMain()
    }

    @Test
    fun withoutFeedsSignInNothingMountsAndFeedsServerIsNotAsked() = runBlocking<Unit> {
        assertNull(withTimeoutOrNull(300.milliseconds) { granted.first { it } })
        assertEquals(0, engine.requestHistory.size)
    }

    @Test
    fun feedsSignInWithItsGrantMountsOnceChatsGrantHoldsToo() = runBlocking<Unit> {
        chatsGrant.value = false
        signIn()
        assertNull(withTimeoutOrNull(300.milliseconds) { granted.first { it } })

        chatsGrant.value = true
        withTimeout(5.seconds) { granted.first { it } }
    }

    @Test
    fun feedsSignInMissingADriveGrantMountsNothing() = runBlocking<Unit> {
        feedDrives = FEED_APP.drives.take(1)
        signIn()
        assertNull(withTimeoutOrNull(300.milliseconds) { granted.first { it } })
        assertEquals(1, engine.requestHistory.size, "Feed's grant was read on its own sign-in")
    }
}
