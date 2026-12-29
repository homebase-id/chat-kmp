package id.homebase.api.client.websockets

import id.homebase.api.MemoryStore
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.HomebaseApp
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.api.youauth.driveGrants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

/** Chat's grants in the socket's handshake answer: taken in before the client hears it's connected, with no request for them. */
class HandshakeGrantsTest {
    private val appKey = ByteArrayUtil.getRndByteArray(16)
    private val driveKey = ByteArrayUtil.getRndByteArray(16)
    private val writeOnlyKey = ByteArrayUtil.getRndByteArray(32)
    private val chatDrive = Uuid.random()

    private var grantsRequests = 0
    private val steps = mutableListOf<String>()
    private var keyAtConnect: ByteArray? = null
    private var handedOn: HandshakeGrants? = null

    private val chat = ChatSocketApp(
        HomebaseApp("chat", Uuid.random()), drives = emptyList(), EventBus(),
        resync = { steps += "$it starts over" },
        onGrants = {
            handedOn = it
            steps += if (it == null) "grants left to be read" else "grants handed on"
        },
    )
    private val router = SocketRouter(chat, emptyList(), socketHandlers = emptyList(), label = "WS[test]")

    @BeforeTest
    fun setUp() {
        ZkKeyStore.storage = MemoryStore()
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.useServer(fetchGrant = { grantsRequests++; error("no server in this test") }, resync = { steps += "$it starts over later" })
    }

    @AfterTest
    fun reset() {
        ZkKeyStore.clear()
        ZkKeyStore.useServer(fetchGrant = { error("no server") }, resync = {})
    }

    // On wasm the keys open in WebCrypto, which completes in real time, not on the test's clock.
    private suspend fun TestScope.connectWith(answer: ClientNotificationPayload) {
        val connection = SocketConnection(backgroundScope, SecureByteArray(ByteArray(16)), sendCommand = {}, chain = DispatchChain()) { on, n ->
            on.handshakeAnswered(n, router, Base64.encode(ByteArray(33)), alive = {}) {
                keyAtConnect = ZkKeyStore.driveKey(chatDrive)
                steps += "connected"
            }
        }
        val connectedBefore = steps.count { it == "connected" }
        connection.receive(answer)
        repeat(500) {
            advanceTimeBy(1_000)
            runCurrent()
            if (steps.count { it == "connected" } > connectedBefore) return
            withContext(Dispatchers.Default) { delay(10) }
        }
    }

    @Test
    fun grantsInTheHandshakeAnswerOpenTheDriveKeysBeforeTheClientHearsItIsConnectedAndNothingAsksForThem() = runTest {
        connectWith(handshakeAnswer(grantsWithKey(chatDrive, driveKey, writeOnlyKey, appKey)))

        assertContentEquals(driveKey, keyAtConnect, "the sync the connect starts has the key")
        assertContentEquals(writeOnlyKey, ZkKeyStore.writeOnlyPrivateKey(chatDrive))
        assertEquals(listOf("$chatDrive starts over", "grants handed on", "connected"), steps)
        assertEquals(0, grantsRequests)
        assertEquals(DrivePermission.ReadWrite, handedOn!!.permissions.driveGrants.single().permissionedDrive.permission)
    }

    @Test
    fun theGrantsAreHandedOnWithTheServersVersionOfThem() = runTest {
        connectWith(handshakeAnswer(grantsWithKey(chatDrive, driveKey, writeOnlyKey, appKey)))
        assertEquals("0123456789abcdef0123456789abcdef", handedOn!!.version)

        connectWith(handshakeAnswer("""{"permissionContext":{"permissionGroups":[]}}"""))
        assertEquals("", handedOn!!.version, "grants the server gave no version are all one version")
    }

    @Test
    fun aHandshakeAnswerWithoutGrantsLeavesThemToBeRead() = runTest {
        connectWith(handshakeAnswer(grants = null))

        assertEquals(listOf("grants left to be read", "connected"), steps)
        assertNull(keyAtConnect)
        assertEquals(0, grantsRequests, "the read is the app's, in the background: the connect doesn't wait for it")
    }

    @Test
    fun grantsTheAppCantTakeInAreLeftToBeReadAndTheClientStillConnects() = runTest {
        // The server's short answer to a version the client names has no permission context; a drive grant without its drive is no grant.
        val sameVersionAgain = """{"appId":"${Uuid.random()}","grantsVersion":"0123456789abcdef0123456789abcdef"}"""
        val unreadable = """{"permissionContext":{"permissionGroups":[{"driveGrants":[{"hasStorageKey":true}]}]}}"""

        connectWith(handshakeAnswer(sameVersionAgain))
        connectWith(handshakeAnswer(unreadable))

        assertEquals(listOf("grants left to be read", "connected", "grants left to be read", "connected"), steps)
    }

    @Test
    fun aKeyTheDeviceHoldsAlreadyStartsNoDriveOver() = runTest {
        val answer = handshakeAnswer(grantsWithKey(chatDrive, driveKey, writeOnlyKey, appKey))
        connectWith(answer)
        steps.clear()

        connectWith(answer)

        assertEquals(listOf("grants handed on", "connected"), steps)
    }
}
