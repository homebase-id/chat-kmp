package id.homebase.core.auth

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.peer.PeerWebSocketManager
import id.homebase.api.client.profile.OwnProfileReader
import id.homebase.api.client.websockets.OdinWebSocketClient
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.api.youauth.YouAuthState
import id.homebase.core.feed.newInMemoryJdbcDriver
import id.homebase.core.session.IdentitySessionQualifier
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.sync.DriveRegistry
import id.homebase.core.unwired
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class AuthConnectionCoordinatorSocketTest {
    /** The database's read lane: runs each read at once, or keeps it until [release]. */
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
            assertTrue(kept.isNotEmpty(), "a read is under way")
            holds = false
            kept.toList().also { kept.clear() }.forEach { it.run() }
        }
    }

    /** A phone's coordinator in a background start; [isOpened] while that start is still signing in. */
    private class Phone(private val test: TestScope, private val isOpened: Boolean = true, atTheFront: Phone.() -> Unit = {}) {
        val reads = Reads()
        private val identity = OdinId("frodo.invalid")
        private val credentials = CredentialsManager()
        private val eventBus = EventBus()
        private val db = DatabaseManager({ newInMemoryJdbcDriver() }, dispatcher = UnconfinedTestDispatcher(test.testScheduler), readDispatcher = reads)
        private val drives = DriveSyncManager(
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
                findFileHeaderByUid = { _, _ -> if (isOpened) open(); null },
                scope = test.backgroundScope,
            ),
            PeerWebSocketManager(credentials, unwired(), eventBus, db, test.backgroundScope),
            IdentitySessionScope(koinApplication { modules(module { scope(IdentitySessionQualifier) {} }) }.koin),
            onPostAuthenticated = { atTheFront() },
            backgroundSyncViaPush = true,
            startsHeadless = true,
            // What it launches runs on the test's clock, up to its first wait.
            scope = test.backgroundScope + UnconfinedTestDispatcher(test.testScheduler),
        )

        private fun open() = coordinator.promoteToForeground()

        val socket get() = field<AuthConnectionCoordinator>("wsClient").get(coordinator) as OdinWebSocketClient?

        /** Started, and run until it waits or is done. */
        suspend fun signIn(token: String = "token"): Job {
            credentials.setActiveCredentials(ApiCredentials.create(identity, token, SecureByteArray(ByteArray(16))))
            return auth(YouAuthState.Authenticated(identity, token, "secret"))
        }

        suspend fun signOut(): Job {
            credentials.removeActiveCredentials()
            return auth(YouAuthState.Unauthenticated)
        }

        private fun auth(state: YouAuthState): Job = (test as CoroutineScope).launch { coordinator.onAuthStateChanged(state) }.also { test.runCurrent() }

        /** Left and opened again, with the read that opening makes kept. */
        fun comesBackReading() {
            coordinator.setForeground(false)
            assertNull(socket, "parked")
            reads.hold()
            coordinator.setForeground(true)
        }

        fun close() {
            socket?.close()
            db.close()
        }

        private inline fun <reified T> field(name: String) = T::class.java.getDeclaredField(name).apply { isAccessible = true }
    }

    private fun phoneTest(isOpened: Boolean = true, atTheFront: Phone.() -> Unit = {}, test: suspend TestScope.(Phone) -> Unit) = runTest {
        val phone = Phone(this, isOpened, atTheFront)
        try {
            test(phone)
        } finally {
            phone.close()
        }
    }

    @Test
    fun aSignInConnectingWhileTheFrontReadsTheDrivesOpensOneSocket() = phoneTest(
        atTheFront = {
            reads.hold()
            coordinator.setForeground(true)
        },
    ) { phone ->
        val signIn = phone.signIn()
        val openedDuringTheRead = phone.socket
        phone.reads.release()
        runCurrent()

        assertTrue(signIn.isCompleted)
        assertNotNull(phone.socket)
        assertEquals(1, setOfNotNull(openedDuringTheRead, phone.socket).size, "sockets opened")
    }

    @Test
    fun signingInAgainOpensANewSocketOnTheNewToken() = phoneTest { phone ->
        phone.signIn()
        val first = assertNotNull(phone.socket)

        phone.signIn(token = "new")
        advanceTimeBy(1_000)

        assertNotSame(first, assertNotNull(phone.socket))
    }

    @Test
    fun aSignOutWhileTheFrontReadsTheDrivesLeavesNoSocket() = phoneTest { phone ->
        assertTrue(phone.signIn().isCompleted)
        phone.comesBackReading()

        val signOut = phone.signOut()
        // Waits behind the sign-out, which waits for the read.
        phone.coordinator.setForeground(true)
        phone.reads.release()
        runCurrent()

        assertTrue(signOut.isCompleted)
        assertNull(phone.socket)
    }

    @Test
    fun aSignOutInTheBackgroundLeavesTheStateASignInStartsFrom() = phoneTest { phone ->
        phone.signIn()
        phone.coordinator.setForeground(false)
        assertEquals(AuthConnectionState(isConnecting = false, isConnected = false), phone.coordinator.connectionState.value, "parked")

        phone.signOut()

        assertEquals(AuthConnectionState(isConnecting = true, isConnected = false), phone.coordinator.connectionState.value)
    }

    @Test
    fun aCallInAProcessNobodyOpenedHasASocketUntilItEnds() = phoneTest(isOpened = false) { phone ->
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
    fun aCallKeepsItsSocketWhenTheAppIsLeft() = phoneTest { phone ->
        phone.signIn()
        val socket = assertNotNull(phone.socket)
        phone.coordinator.holdWebSocket("call")

        phone.coordinator.setForeground(false)
        assertSame(socket, phone.socket)

        phone.coordinator.releaseWebSocket("call")
        assertNull(phone.socket)
    }

    @Test
    fun aChangedDriveListOpensANewSocketOnlyAtTheFront() = phoneTest { phone ->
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
    fun aSecondDriveListChangeDuringTheFirstOnesReadStillEndsInASocket() = phoneTest { phone ->
        phone.signIn()

        phone.reads.hold()
        phone.coordinator.unmountDrive(Uuid.random(), persist = false)
        advanceTimeBy(1_000)
        phone.coordinator.unmountDrive(Uuid.random(), persist = false)
        phone.reads.release()
        advanceTimeBy(1_000)

        assertNotNull(phone.socket)
    }
}
