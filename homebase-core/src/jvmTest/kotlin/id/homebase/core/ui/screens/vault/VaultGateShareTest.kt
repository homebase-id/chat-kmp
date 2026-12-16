package id.homebase.core.ui.screens.vault

import androidx.lifecycle.viewModelScope
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.chat.miniapp.MiniAppGate
import id.homebase.chat.miniapp.MiniAppSignIn
import id.homebase.core.clipboard.platformFileFromPath
import id.homebase.core.config.getVaultPermissionExtensionConfig
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.share.ShareCacheStorage
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.SharedContentDescriptor
import id.homebase.core.share.SharedContentType
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import kotlinx.coroutines.delay
import java.io.IOException
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.Executors
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class VaultGateShareTest {
    private val storage = ShareCacheStorage()
    private val shares = VaultShareFlowState(ShareContentProcessor(storage))
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var online = false
    private val http = HttpClient(
        MockEngine {
            if (!online) throw IOException("offline")
            val config = getVaultPermissionExtensionConfig()
            val grants = config.drives.joinToString(",") {
                """{ "permissionedDrive": { "drive": { "alias": "${it.alias}", "type": "${it.type}" }, "permission": "readwrite" } }"""
            }
            val keys = config.permissions.joinToString(",") { it.value.toString() }
            val context = """{ "caller": { "odinId": "frodo.example.com", "securityLevel": "app" }, "permissionContext": { "permissionGroups": [ { "driveGrants": [ $grants ], "permissionSet": { "keys": [ $keys ] } } ] } }"""
            respond(context, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        },
    )
    private val credentials = CredentialsManager()
    private val check = credentials.let {
        ExtendPermissionViewModel(
            SecurityContextProvider(http, it), it, EventBus(), getVaultPermissionExtensionConfig(),
            autoCheck = false, recheckOnAuthorizationFailure = false, showsDialog = false,
        )
    }
    private val signIn = object : MiniAppSignIn {
        override val needsSetUp = MutableStateFlow(true)
        override val token = MutableStateFlow<String?>(null)
        override val failed = MutableStateFlow(false)
        override val onPage = MutableStateFlow(false)
        override fun press(action: suspend () -> Unit) = Unit
        override fun withdraw() = Unit
        override fun signInAgain() = Unit
    }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(main)

    @AfterTest
    fun tearDown() {
        runBlocking {
            scope.coroutineContext.job.cancelAndJoin()
            check.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
        http.close()
        storage.clearSharedContent()
        Dispatchers.resetMain()
        main.close()
    }

    private fun draft(): File {
        val name = "vault-left/0/a.jpg"
        val file = File(ShareContentProcessor(storage).resolveFilePath(name)).apply { parentFile.mkdirs(); writeText("x") }
        shares.setDraft(
            VaultShareDraft(
                listOf(platformFileFromPath(file.path)), emptyList(),
                SharedContentDescriptor(contentType = SharedContentType.FILE, fileNames = listOf(name), mimeTypes = listOf("image/jpeg")),
            ),
        )
        return file
    }

    private suspend fun leftAt(installed: Boolean, onDevice: Boolean = false) {
        val gate = MiniAppGate(check, signIn, scope, ownDrive = vaultLabeledDrive.drive, onDevice = { onDevice }, onLeftNotSetUp = shares::clear)
        val screen = Any()
        gate.hosted(screen)
        gate.start()
        withTimeout(5.seconds) { gate.state.first { it.installed == installed } }
        gate.left(screen)
    }

    @Test
    fun aShareLeftAtTheSetUpScreenIsDropped() = runBlocking {
        val file = draft()

        leftAt(installed = false)

        withTimeout(5.seconds) { shares.pending.first { it == null } }
        assertFalse(file.exists())
    }

    @Test
    fun aShareLeftForTheSetUpPageIsKeptForTheSignIn() = runBlocking {
        val file = draft()
        val gate = MiniAppGate(check, signIn, scope, ownDrive = vaultLabeledDrive.drive, onLeftNotSetUp = shares::clear)
        val screen = Any()
        gate.hosted(screen)
        gate.start()
        withTimeout(5.seconds) { gate.state.first { it.installed == false } }
        signIn.onPage.value = true

        gate.left(screen)
        delay(300)
        assertNotNull(shares.pending.value)

        online = true
        credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.example.com"), "vault-token", SecureByteArray(ByteArray(16) { 1 })))
        signIn.needsSetUp.value = false
        signIn.token.value = "vault-token"
        signIn.onPage.value = false
        gate.hosted(Any())
        gate.start()
        withTimeout(5.seconds) { gate.granted() }

        assertNotNull(shares.consume(), "the share waits for the screen to add it")
        assertTrue(file.exists())
    }

    @Test
    fun aShareLeftOfflineOnAnInstalledVaultIsKept() = runBlocking {
        val file = draft()
        credentials.setActiveCredentials(ApiCredentials.create(OdinId("frodo.example.com"), "vault-token", SecureByteArray(ByteArray(16) { 1 })))
        signIn.needsSetUp.value = false
        signIn.token.value = "vault-token"

        leftAt(installed = true, onDevice = true)
        delay(300)

        assertNotNull(shares.pending.value)
        assertTrue(file.exists())
    }
}
