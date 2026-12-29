package id.homebase.api.client.websockets

import id.homebase.api.MemoryStore
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.buildCredentials
import id.homebase.api.sync.buildManager
import id.homebase.api.sync.database.CursorStorage
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.createInMemoryDatabase
import id.homebase.api.sync.emptyOkBody
import id.homebase.api.sync.realWait
import id.homebase.api.sync.sent
import id.homebase.api.youauth.HomebaseApp
import id.homebase.api.youauth.ZkKeyStore
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.uuid.Uuid

/** A drive key that arrives with the handshake answer, and the sync the connect then starts. */
class HandshakeKeyResyncTest {
    private val appKey = ByteArrayUtil.getRndByteArray(16)
    private val chatDrive = Uuid.random()
    private val whereTheLastSyncGotTo = QueryBatchCursor.fromStartPoint(UnixTimeUtc(111_222L))

    // The cursor each request for the Chat drive came with; null reads it from the start.
    private val asked = MutableStateFlow(emptyList<String?>())
    private val serverHolds = MutableStateFlow(false)
    private val connected = MutableStateFlow(false)
    private val syncedAfterConnect = MutableStateFlow(false)

    private val engine = MockEngine { request ->
        asked.update { it + request.sent<QueryBatchRequest>().resultOptionsRequest.cursorState }
        serverHolds.first { !it }
        respond(emptyOkBody(cursorState = whereTheLastSyncGotTo.toJson()), HttpStatusCode.OK)
    }

    @BeforeTest
    fun setUp() {
        ZkKeyStore.storage = MemoryStore()
        ZkKeyStore.saveAppKey(appKey)
    }

    @AfterTest
    fun reset() {
        ZkKeyStore.clear()
        ZkKeyStore.useServer(fetchGrant = { error("no server") }, resync = {})
    }

    private suspend fun TestScope.mounted(db: DatabaseManager): DriveSyncManager {
        val manager = buildManager(db, buildCredentials(), EventBus(), backgroundScope, mandatoryDrives = mapOf(chatDrive to "Chat"), mockEngine = engine)
        ZkKeyStore.useServer(fetchGrant = { error("no server in this test") }, resync = manager::resyncDriveLater)
        manager.ensureMandatoryMounted()
        return manager
    }

    // As the app does: the drive's key from the handshake answer, then on "connected" the sync.
    private suspend fun TestScope.connect(manager: DriveSyncManager) {
        val chat = ChatSocketApp(HomebaseApp("chat", Uuid.random()), drives = emptyList(), EventBus(), resync = manager::resyncDriveAtConnect)
        val router = SocketRouter(chat, emptyList(), socketHandlers = emptyList(), label = "WS[test]")
        val connection = SocketConnection(backgroundScope, SecureByteArray(ByteArray(16)), sendCommand = {}, chain = DispatchChain()) { on, n ->
            on.handshakeAnswered(n, router, Base64.encode(ByteArray(33)), alive = {}) {
                connected.value = true
                backgroundScope.launch {
                    manager.start()
                    manager.syncAll()
                    syncedAfterConnect.value = true
                }
            }
        }
        connection.receive(handshakeAnswer(grantsWithKey(chatDrive, ByteArrayUtil.getRndByteArray(16), ByteArrayUtil.getRndByteArray(32), appKey)))
        realWait { connected.first { it } }
    }

    @Test
    fun aKeyThatArrivesOnAFirstConnectLeavesTheDriveOneRound() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val manager = mounted(db)

            connect(manager)
            realWait { syncedAfterConnect.first { it } }
            runCurrent()

            assertFalse(manager.isSyncing(chatDrive), "no second round follows the one the connect started")
            assertEquals(listOf<String?>(null), asked.value)
        }
        db.close()
    }

    @Test
    fun aKeyThatArrivesWhileARoundIsInFlightDoesntHoldTheConnectBackAndTheDriveStartsOverAfterThatRound() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            CursorStorage(db, chatDrive).saveCursor(whereTheLastSyncGotTo)
            val manager = mounted(db)
            serverHolds.value = true
            manager.start()
            launch { manager.syncAll() }
            realWait { asked.first { it.size == 1 } }

            connect(manager)
            assertEquals(listOf<String?>(whereTheLastSyncGotTo.toJson()), asked.value, "connected while the round in flight still waits for its answer")

            serverHolds.value = false
            realWait { asked.first { it.size >= 2 } }
            assertEquals(null, asked.value[1])
        }
        db.close()
    }
}
