package id.homebase.api.client.websockets

import id.homebase.api.MemoryStore
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.HomebaseApp
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.api.youauth.driveGrants
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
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

    private val store = MemoryStore()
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

    @BeforeTest
    fun setUp() {
        ZkKeyStore.storage = store
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.useServer(fetchGrant = { grantsRequests++; error("no server in this test") }, resync = { steps += "$it starts over later" })
    }

    @AfterTest
    fun reset() {
        ZkKeyStore.clear()
        ZkKeyStore.useServer(fetchGrant = { error("no server") }, resync = {})
    }

    private suspend fun TestScope.connectWith(answer: ClientNotificationPayload) {
        val connectedBefore = steps.count { it == "connected" }
        connectionOpenedBy(chat) {
            keyAtConnect = ZkKeyStore.driveKey(chatDrive)
            steps += "connected"
        }.receive(answer)
        settleUntil { steps.count { it == "connected" } > connectedBefore }
    }

    @Test
    fun grantsInTheHandshakeAnswerOpenTheDriveKeysBeforeTheClientHearsItIsConnectedAndNothingAsksForThem() = runTest {
        connectWith(handshakeAnswer(grantsWithKey(chatDrive, driveKey, writeOnlyKey, appKey)))

        assertContentEquals(driveKey, keyAtConnect, "the sync the connect starts has the key")
        assertContentEquals(writeOnlyKey, ZkKeyStore.writeOnlyPrivateKey(chatDrive))
        assertEquals(listOf("$chatDrive starts over", "grants handed on", "connected"), steps)
        assertEquals(0, grantsRequests)
        assertEquals(DrivePermission.ReadWrite, handedOn!!.permissions.driveGrants.single().permissionedDrive.permission)
        assertEquals("0123456789abcdef0123456789abcdef", handedOn!!.version)
    }

    @Test
    fun grantsTheServerGaveNoVersionAreAllOneVersion() = runTest {
        connectWith(handshakeAnswer("""{"permissionContext":{"permissionGroups":[]}}"""))

        assertEquals("", handedOn!!.version)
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

    // The socket is closed some steps after the key store is cleared: an answer handled in between is the last identity's.
    @Test
    fun aHandshakeAnswerHandledAfterASignOutIsTakenByNobody() = runTest {
        ZkKeyStore.clear()

        connectWith(handshakeAnswer(grantsWithKey(chatDrive, driveKey, writeOnlyKey, appKey)))

        assertEquals(emptyMap(), store.values, "the next sign-in doesn't start with this one's drives, locked")
        assertEquals(listOf("connected"), steps, "no drive starts over, and no grants are handed on or left to be read")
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
