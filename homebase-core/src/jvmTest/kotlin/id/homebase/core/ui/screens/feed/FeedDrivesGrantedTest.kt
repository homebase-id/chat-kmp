package id.homebase.core.ui.screens.feed

import androidx.lifecycle.viewModelScope
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.chat.miniapp.MiniAppDrive
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.core.TestMiniAppSignIn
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
import kotlinx.coroutines.flow.Flow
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
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.seconds

// Feed's gate: each of its drives mounts on Feed's own sign-in once its grant reads it.
class FeedDrivesGrantedTest {
    private var feedDrives = FEED_APP.drives
    private var keys = feedAppRegistration.permissions
    private val engine = MockEngine {
        val grants = feedDrives.joinToString(",") {
            """{ "permissionedDrive": { "drive": { "alias": "${it.alias.toHexString()}", "type": "${it.type.toHexString()}" }, "permission": "readwrite" } }"""
        }
        val keyList = keys.joinToString(",") { it.value.toString() }
        val context = """{ "caller": { "odinId": "frodo.example.com", "securityLevel": "app" }, "permissionContext": { "permissionGroups": [ { "driveGrants": [ $grants ], "permissionSet": { "keys": [ $keyList ] } } ] } }"""
        respond(context, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
    }
    private val http = HttpClient(engine)
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mounted = CopyOnWriteArraySet<LabeledDrive>()
    private val feedDenied = MutableStateFlow(false)
    private val channelDenied = MutableStateFlow(false)

    private val signIn = TestMiniAppSignIn()

    private lateinit var check: ExtendPermissionViewModel

    private fun gate(): MiniAppGate {
        val credentials = CredentialsManager()
        runBlocking { credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.example.com"), "feed-token", SecureByteArray(ByteArray(16) { 1 }))) }
        check = ExtendPermissionViewModel(
            SecurityContextProvider(http, credentials), credentials, EventBus(), getFeedAppPermissionExtensionConfig(),
            autoCheck = false, recheckOnAuthorizationFailure = false, showsDialog = false,
        )
        fun drive(drive: LabeledDrive, denied: Flow<Boolean>) = MiniAppDrive(drive.drive, { drive in mounted }, denied, { false }) { mounted += drive }
        val mounts = listOf(drive(feedLabeledDrive, feedDenied), drive(publicChannelLabeledDrive, channelDenied))
        return MiniAppGate(check, signIn, scope, mounts).also { it.start() }
    }

    private fun signIn() = signIn.signedIn("feed-token")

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
    fun theChannelDriveMountsOnceTheGrantReadsItWhileStillMissingSomethingElse() = runBlocking<Unit> {
        feedDrives = listOf(feedLabeledDrive.drive)
        keys = keys.drop(1)
        val gate = gate()
        signIn()
        waitFor(setOf(feedLabeledDrive))

        feedDrives = FEED_APP.drives
        gate.resumed()

        waitFor(setOf(feedLabeledDrive, publicChannelLabeledDrive))
        assertFalse(gate.state.value.granted)
    }

    @Test
    fun aChannelDriveDeniedWhileTheGrantStillReadsItMountsAgain() = runBlocking<Unit> {
        gate()
        signIn()
        waitFor(setOf(feedLabeledDrive, publicChannelLabeledDrive))

        mounted -= publicChannelLabeledDrive
        channelDenied.value = true

        waitFor(setOf(feedLabeledDrive, publicChannelLabeledDrive))
    }

    @Test
    fun aChannelDriveDeniedAfterTheFeedDriveMountsAgainToo() = runBlocking<Unit> {
        gate()
        signIn()
        waitFor(setOf(feedLabeledDrive, publicChannelLabeledDrive))
        mounted -= feedLabeledDrive
        feedDenied.value = true
        waitFor(setOf(feedLabeledDrive, publicChannelLabeledDrive))

        mounted -= publicChannelLabeledDrive
        channelDenied.value = true

        waitFor(setOf(feedLabeledDrive, publicChannelLabeledDrive))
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
