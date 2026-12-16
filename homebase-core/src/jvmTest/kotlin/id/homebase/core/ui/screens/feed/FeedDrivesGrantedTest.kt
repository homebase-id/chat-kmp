package id.homebase.core.ui.screens.feed

import androidx.lifecycle.viewModelScope
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.chat.miniapp.MiniAppSignIn
import id.homebase.core.config.FEED_APP
import id.homebase.core.config.LabeledDrive
import id.homebase.core.config.feedAppRegistration
import id.homebase.core.config.feedLabeledDrive
import id.homebase.core.config.getFeedAppPermissionExtensionConfig
import id.homebase.core.config.publicChannelLabeledDrive
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

// Feed's gate and hook: a drive mounts on Feed's own sign-in once its grant reads it.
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
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mounted = CopyOnWriteArraySet<LabeledDrive>()

    private val signIn = object : MiniAppSignIn {
        override val needsSetUp = MutableStateFlow(true)
        override val token = MutableStateFlow<String?>(null)
        override val failed = MutableStateFlow(false)
        override fun press(action: suspend () -> Unit) = Unit
        override fun withdraw() = Unit
        override fun signInAgain() = Unit
    }

    private lateinit var check: ExtendPermissionViewModel

    private fun gate(): MiniAppGate {
        val credentials = CredentialsManager()
        runBlocking { credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.example.com"), "feed-token", SecureByteArray(ByteArray(16) { 1 }))) }
        check = ExtendPermissionViewModel(
            SecurityContextProvider(http, credentials), credentials, EventBus(), getFeedAppPermissionExtensionConfig(),
            autoCheck = false, recheckOnAuthorizationFailure = false, showsDialog = false,
        )
        return MiniAppGate(check, signIn, scope, ownDrive = feedLabeledDrive.drive, onInstalled = {
            installFeed(check.unreadableDrives.value) { mounted += it }
        }).also { it.start() }
    }

    private fun signIn() {
        signIn.token.value = "feed-token"
        signIn.needsSetUp.value = false
    }

    private suspend fun waitFor(drives: Set<LabeledDrive>) = withTimeout(5.seconds) { while (mounted != drives) delay(20) }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(main)

    @AfterTest
    fun tearDown() {
        runBlocking {
            scope.coroutineContext.job.cancelAndJoin()
            check.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
        http.close()
        Dispatchers.resetMain()
        main.close()
    }

    @Test
    fun withoutFeedsSignInNothingMountsAndFeedsServerIsNotAsked() = runBlocking<Unit> {
        gate()
        delay(300)

        assertEquals(emptySet(), mounted)
        assertEquals(0, engine.requestHistory.size)
    }

    @Test
    fun feedsSignInWithItsGrantMountsBothDrives() = runBlocking<Unit> {
        gate()
        signIn()

        waitFor(setOf(feedLabeledDrive, publicChannelLabeledDrive))
    }

    @Test
    fun aGrantMissingThePublicChannelMountsTheFeedDriveOnly() = runBlocking<Unit> {
        feedDrives = listOf(feedLabeledDrive.drive)
        gate()
        signIn()

        waitFor(setOf(feedLabeledDrive))
        delay(300)
        assertEquals(setOf(feedLabeledDrive), mounted)
    }

    @Test
    fun aGrantMissingTheFeedDriveMountsNothing() = runBlocking<Unit> {
        feedDrives = listOf(publicChannelLabeledDrive.drive)
        gate()
        signIn()
        withTimeout(5.seconds) { while (engine.requestHistory.isEmpty()) delay(20) }
        delay(300)

        assertEquals(emptySet(), mounted, "Feed's grant was read on its own sign-in")
    }
}
