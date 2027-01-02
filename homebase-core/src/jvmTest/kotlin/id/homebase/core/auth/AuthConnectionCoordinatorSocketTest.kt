package id.homebase.core.auth

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.peer.PeerWebSocketManager
import id.homebase.api.client.profile.OwnProfileReader
import id.homebase.api.client.websockets.OdinWebSocketClient
import id.homebase.api.client.websockets.SocketApp
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.storage.SecureKeyValueStore
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.AppDrives
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.CallerContext
import id.homebase.api.youauth.DriveGrant
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.DriveReference
import id.homebase.api.youauth.PermissionContext
import id.homebase.api.youauth.PermissionGroup
import id.homebase.api.youauth.PermissionedDrive
import id.homebase.api.youauth.SecurityContext
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.api.youauth.YouAuthState
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.core.config.LabeledDrive
import id.homebase.core.config.VAULT_APP
import id.homebase.core.config.stickerLabeledDrive
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.feed.newInMemoryJdbcDriver
import id.homebase.core.session.IdentitySessionQualifier
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.sync.DriveRegistry
import id.homebase.core.sync.REGISTRY_UNIQUE_ID
import id.homebase.core.sync.RegistryDriveFileType
import id.homebase.core.ui.screens.filesync.MemoryStore
import id.homebase.core.ui.screens.filesync.NoFiles
import id.homebase.core.unwired
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.coroutines.CoroutineContext
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

class AuthConnectionCoordinatorSocketTest {
    /**
     * The database's read lane: runs each read at once, or keeps it until [release]. Opening a socket
     * reads nothing now. A test that holds while one opens shows two callers interleaving where it does read.
     */
    private class Reads : CoroutineDispatcher() {
        private val kept = mutableListOf<Runnable>()
        private var holds = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (holds) kept += block else block.run()
        }

        fun hold() {
            holds = true
        }

        fun release() {
            holds = false
            kept.toList().also { kept.clear() }.forEach { it.run() }
        }
    }

    /** A phone's coordinator in a background start; [isOpened] while that start is still signing in. */
    private class Phone(
        private val test: TestScope,
        private val isOpened: Boolean = true,
        apps: AppDrives = AppDrives(),
        // What it launches runs on the test's clock, up to its first wait.
        scope: CoroutineScope = test.backgroundScope + UnconfinedTestDispatcher(test.testScheduler),
        onPostAuthenticated: Phone.() -> Unit = {},
    ) {
        val reads = Reads()
        var serverRegistry: List<LabeledDrive>? = null
        private val identity = OdinId("frodo.invalid")
        private val credentials = CredentialsManager()
        private val eventBus = EventBus()
        private val db = DatabaseManager({ newInMemoryJdbcDriver() }, dispatcher = UnconfinedTestDispatcher(test.testScheduler), readDispatcher = reads)
        val drives = DriveSyncManager(
            DriveQueryProvider(HttpClient(MockEngine { awaitCancellation() }), credentials), credentials, eventBus, test.backgroundScope, db,
            mandatoryDrives = emptyMap(),
        )
        val coordinator: AuthConnectionCoordinator = AuthConnectionCoordinator(
            credentials,
            // Its constructor isn't visible here: what a sign-in and a sign-out use of it.
            unwired<OwnerSessionRepository>().also {
                field<OwnerSessionRepository>("_user").set(it, MutableStateFlow<OwnerSession?>(null))
                field<OwnerSessionRepository>("readMutex").set(it, Mutex())
                field<OwnerSessionRepository>("ownProfileReader").set(it, OwnProfileReader(db, credentials, eventBus))
            },
            unwired<YouAuthFlowManager>().also { field<YouAuthFlowManager>("authState").set(it, MutableStateFlow(YouAuthState.Initializing)) },
            drives,
            OutboxSync(db, unwired<DriveOutboxUploader>(), eventBus, test.backgroundScope),
            eventBus,
            db,
            DriveRegistry(
                credentials, db,
                getFileHeaderByUid = { _, _ -> null }, uploadFile = {}, updateFileByUniqueId = {}, eventBus = eventBus,
                findFileHeaderByUid = { _, _ -> if (isOpened) open(); serverRegistry?.let { registryFile(OdinSystemSerializer.serialize(it)) } },
                scope = test.backgroundScope,
            ),
            PeerWebSocketManager(credentials, unwired(), eventBus, db, test.backgroundScope),
            IdentitySessionScope(koinApplication { modules(module { scope(IdentitySessionQualifier) {} }) }.koin),
            onPostAuthenticated = { onPostAuthenticated(this) },
            backgroundSyncViaPush = true,
            appDrives = apps,
            startsHeadless = true,
            scope = scope,
        )

        private fun open() = coordinator.promoteToForeground()

        val socket get() = field<AuthConnectionCoordinator>("wsClient").get(coordinator) as OdinWebSocketClient?

        /** The add-on drives it asks the server for news of. */
        val subscribed: Set<LabeledDrive>
            get() {
                @Suppress("UNCHECKED_CAST")
                val all = field<SocketApp>("allDrives").get(assertNotNull(socket).apps.opener) as List<TargetDrive>
                return addOns.filter { it.drive in all }.toSet()
            }

        /** The registry as this device last synced it. */
        suspend fun registryHere(content: String) {
            val identityId = ApiCredentials.create(identity, "token", SecureByteArray(ByteArray(16))).getIdentityId()
            val record = MainIndexMetaHelpers.HomebaseFileProcessor(db)
                .convertFileHeaderToDriveMainIndexRecord(identityId, SystemDriveConstants.chatDrive.alias, registryFile(content))
            MainIndexMetaHelpers.upsertDriveMainIndex(db, record)
        }

        private fun registryFile(content: String) = HomebaseFile(
            fileId = Uuid.random(),
            driveId = SystemDriveConstants.chatDrive.alias,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
            fileMetadata = FileMetadata(
                created = UnixTimeUtc(0), updated = UnixTimeUtc(0),
                appData = AppFileMetaData(uniqueId = REGISTRY_UNIQUE_ID, fileType = RegistryDriveFileType, content = content),
            ),
            serverMetadata = ServerMetadata(),
        )

        /** Started, and run until it waits or is done. */
        suspend fun signIn(token: String = "token"): Job {
            credentials.setActiveCredentials(ApiCredentials.create(identity, token, SecureByteArray(ByteArray(16))))
            return auth(YouAuthState.Authenticated(identity, token, "secret"))
        }

        suspend fun signOut(): Job {
            dropCredentials()
            return auth(YouAuthState.Unauthenticated)
        }

        /** Without them a client tries to connect, and never gets as far as the network. */
        suspend fun dropCredentials() = credentials.removeActiveCredentials()

        private fun auth(state: YouAuthState): Job = (test as CoroutineScope).launch { coordinator.onAuthStateChanged(state) }.also { test.runCurrent() }

        suspend fun backFromOwnerConsole() = eventBus.emit(BackendEvent.PermissionsExtensionReturned())

        fun close() {
            socket?.close()
            db.close()
        }

        private inline fun <reified T> field(name: String) = T::class.java.getDeclaredField(name).apply { isAccessible = true }
    }

    /** The add-on drives the server lets this app read; null: it can't be asked. */
    private var granted: Set<LabeledDrive>? = null

    @BeforeTest
    fun answerGrants() {
        ZkKeyStore.storage = MemoryStore()
        ZkKeyStore.useServer(fetchGrant = { grantsFor(granted ?: error("no server in this test")) }, resync = {})
    }

    @AfterTest
    fun forgetGrants() {
        ZkKeyStore.useServer(fetchGrant = { error("no server in this test") }, resync = {})
        ZkKeyStore.storage = SecureKeyValueStore
    }

    private fun phoneTest(
        isOpened: Boolean = true,
        apps: AppDrives = AppDrives(),
        onPostAuthenticated: Phone.() -> Unit = {},
        test: suspend TestScope.(Phone) -> Unit,
    ) = runTest {
        val phone = Phone(this, isOpened, apps, onPostAuthenticated = onPostAuthenticated)
        try {
            test(phone)
        } finally {
            phone.close()
        }
    }

    @Test
    fun signInAndForegroundOpenOneSocket() = phoneTest(
        onPostAuthenticated = {
            reads.hold()
            coordinator.setForeground(true)
        },
    ) { phone ->
        val signIn = phone.signIn()
        val openedBySignIn = phone.socket
        phone.reads.release()
        runCurrent()

        assertTrue(signIn.isCompleted)
        assertNotNull(phone.socket)
        assertEquals(1, setOfNotNull(openedBySignIn, phone.socket).size, "sockets opened")
    }

    // On real threads, so callers do get in between each other.
    @Test
    fun concurrentCallersLeaveOneSocket() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val phone = Phone(this, scope = scope)
        // The coordinator's own, for good. A client has one more, its connection loop, until it's closed.
        val lasting = scope.coroutineContext.job.children.toSet()
        fun running() = scope.coroutineContext.job.children.count { it !in lasting && it.isActive }
        suspend fun settle(sockets: Int) {
            withTimeoutOrNull(5.seconds) { while (running() != sockets || (phone.socket != null) != (sockets > 0)) delay(5) }
                ?: fail("${running()} clients not closed, expected $sockets")
        }
        try {
            phone.signIn().join()
            phone.dropCredentials()
            withContext(Dispatchers.Default) {
                repeat(200) {
                    val call = launch {
                        phone.coordinator.holdWebSocket("call")
                        phone.coordinator.releaseWebSocket("call")
                    }
                    phone.coordinator.setForeground(true)
                    call.join()
                    phone.coordinator.setForeground(false)
                }
                phone.coordinator.setForeground(true)
                settle(sockets = 1)
                phone.coordinator.setForeground(false)
                settle(sockets = 0)
            }
        } finally {
            phone.close()
            scope.cancel()
        }
    }

    @Test
    fun signInAgainReplacesSocket() = phoneTest { phone ->
        phone.signIn()
        val first = assertNotNull(phone.socket)

        phone.signIn(token = "new")
        advanceTimeBy(1_000)

        assertNotSame(first, assertNotNull(phone.socket))
    }

    @Test
    fun signOutWhileReopeningLeavesNoSocket() = phoneTest { phone ->
        assertTrue(phone.signIn().isCompleted)
        phone.coordinator.setForeground(false)
        phone.reads.hold()
        phone.coordinator.setForeground(true)

        val signOut = phone.signOut()
        phone.coordinator.setForeground(true)
        phone.reads.release()
        runCurrent()

        assertTrue(signOut.isCompleted)
        assertNull(phone.socket)
    }

    @Test
    fun signOutInBackgroundResetsConnectionState() = phoneTest { phone ->
        phone.signIn()
        phone.coordinator.setForeground(false)
        assertEquals(AuthConnectionState(isConnecting = false, isConnected = false), phone.coordinator.connectionState.value, "parked")

        phone.signOut()

        assertEquals(AuthConnectionState(isConnecting = true, isConnected = false), phone.coordinator.connectionState.value)
    }

    @Test
    fun callInHeadlessProcessKeepsSocketUntilItEnds() = phoneTest(isOpened = false) { phone ->
        phone.coordinator.holdWebSocket("call")
        phone.signIn()
        val socket = assertNotNull(phone.socket)

        phone.coordinator.holdWebSocket("another")
        phone.coordinator.releaseWebSocket("another")
        assertSame(socket, phone.socket)

        phone.coordinator.releaseWebSocket("call")
        assertNull(phone.socket)
    }

    @Test
    fun callKeepsSocketInBackground() = phoneTest { phone ->
        phone.signIn()
        val socket = assertNotNull(phone.socket)
        phone.coordinator.holdWebSocket("call")

        phone.coordinator.setForeground(false)
        assertSame(socket, phone.socket)

        phone.coordinator.releaseWebSocket("call")
        assertNull(phone.socket)
    }

    @Test
    fun changedDrivesReplaceSocketOnlyInForeground() = phoneTest { phone ->
        phone.signIn()
        val first = assertNotNull(phone.socket)

        phone.coordinator.unmountDrive(Uuid.random(), persist = false)
        advanceTimeBy(1_000)
        assertNotSame(first, assertNotNull(phone.socket))

        phone.coordinator.setForeground(false)
        phone.coordinator.unmountDrive(Uuid.random(), persist = false)
        advanceTimeBy(1_000)
        assertNull(phone.socket)

        phone.coordinator.setForeground(true)
        assertNotNull(phone.socket)
    }

    @Test
    fun twoDriveChangesInARowLeaveASocket() = phoneTest { phone ->
        phone.signIn()

        phone.reads.hold()
        phone.coordinator.unmountDrive(Uuid.random(), persist = false)
        advanceTimeBy(1_000)
        phone.coordinator.unmountDrive(Uuid.random(), persist = false)
        phone.reads.release()
        advanceTimeBy(1_000)

        assertNotNull(phone.socket)
    }

    @Test
    fun socketFollowsDrivesTurnedOnAndOff() = phoneTest { phone ->
        phone.signIn()
        assertEquals(emptySet(), phone.subscribed)

        phone.coordinator.mountDrive(stickerLabeledDrive)
        advanceTimeBy(1_000)
        assertEquals(setOf(stickerLabeledDrive), phone.subscribed)

        phone.coordinator.mountDrive(vaultLabeledDrive)
        phone.coordinator.unmountDrive(stickerLabeledDrive.drive.alias)
        advanceTimeBy(1_000)
        assertEquals(setOf(vaultLabeledDrive), phone.subscribed)
    }

    @Test
    fun driveTurnedOnDuringFirstSignInIsSubscribed() = phoneTest { phone ->
        phone.reads.hold()
        phone.signIn()
        phone.coordinator.mountDrive(stickerLabeledDrive, persist = false)
        phone.reads.release()
        advanceTimeBy(1_000)

        assertEquals(setOf(stickerLabeledDrive), phone.subscribed)
    }

    @Test
    fun appDriveMountedAgainKeepsSocket() = phoneTest(apps = vaultsOwnSignIn()) { phone ->
        phone.signIn()
        phone.coordinator.mountDrive(vaultLabeledDrive, persist = false)
        advanceTimeBy(1_000)
        val socket = assertNotNull(phone.socket)

        phone.coordinator.mountDrive(vaultLabeledDrive, persist = false)
        advanceTimeBy(1_000)

        assertSame(socket, phone.socket)
    }

    @Test
    fun signInAgainKeepsDriveNotYetInRegistry() = phoneTest { phone ->
        phone.signIn()
        phone.coordinator.mountDrive(stickerLabeledDrive)

        phone.signIn(token = "new")
        advanceTimeBy(1_000)

        assertEquals(setOf(stickerLabeledDrive), phone.subscribed)
    }

    @Test
    fun unreadableRegistryRowStillGivesTheServersDrives() = phoneTest { phone ->
        phone.registryHere("not a registry")
        phone.serverRegistry = listOf(stickerLabeledDrive)

        phone.signIn()

        assertEquals(setOf(stickerLabeledDrive), phone.subscribed)
    }

    @Test
    fun signInAgainUsesNewTokensGrants() = phoneTest { phone ->
        granted = emptySet()
        phone.signIn()
        // Turned on on another device since, and the new token may read it.
        phone.registryHere(OdinSystemSerializer.serialize(listOf(stickerLabeledDrive)))
        granted = setOf(stickerLabeledDrive)
        phone.signIn(token = "new")
        advanceTimeBy(1_000)

        assertTrue(stickerLabeledDrive.drive.alias in phone.drives.driveStatuses.value, "synced")
        assertEquals(setOf(stickerLabeledDrive), phone.subscribed)
    }

    @Test
    fun deniedDriveGivenBackIsSubscribed() = phoneTest { phone ->
        granted = setOf(stickerLabeledDrive)
        phone.signIn()
        phone.coordinator.mountDrive(stickerLabeledDrive)
        advanceTimeBy(1_000)
        assertEquals(setOf(stickerLabeledDrive), phone.subscribed)

        granted = emptySet()
        phone.backFromOwnerConsole()
        advanceTimeBy(1_000)
        assertEquals(emptySet(), phone.subscribed)

        granted = setOf(stickerLabeledDrive)
        phone.backFromOwnerConsole()
        advanceTimeBy(1_000)
        assertEquals(setOf(stickerLabeledDrive), phone.subscribed)
    }

    // Its next sync would be refused and unmount it; until then the server would close a socket that asks for it.
    @Test
    fun mountedDriveWhoseGrantIsGoneIsNotSubscribed() = phoneTest { phone ->
        granted = setOf(stickerLabeledDrive)
        phone.signIn()
        phone.coordinator.mountDrive(stickerLabeledDrive)
        advanceTimeBy(1_000)

        granted = setOf(vaultLabeledDrive)
        phone.coordinator.mountDrive(vaultLabeledDrive)
        advanceTimeBy(1_000)

        assertTrue(stickerLabeledDrive.drive.alias in phone.drives.driveStatuses.value, "still mounted")
        assertEquals(setOf(vaultLabeledDrive), phone.subscribed)
    }

    private fun vaultsOwnSignIn(): AppDrives {
        val session = AppSession(VAULT_APP)
        val http = HttpClient(MockEngine { awaitCancellation() })
        return AppDrives(listOf(vaultLabeledDrive.drive to AppClient(session, http, NoFiles, DriveFileProviderCached(http, session.credentials, NoFiles))))
    }

    private fun grantsFor(drives: Set<LabeledDrive>) = SecurityContext(
        CallerContext(securityLevel = "app"),
        PermissionContext(listOf(PermissionGroup(driveGrants = drives.map {
            DriveGrant(PermissionedDrive(DriveReference(it.drive.alias.toString(), it.drive.type.toString()), listOf(DrivePermission.Read)))
        }))),
    )

    private companion object {
        val addOns = setOf(stickerLabeledDrive, vaultLabeledDrive)
    }
}
