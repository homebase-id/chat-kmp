package id.homebase.api.client.websockets

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import id.homebase.api.MemoryStore
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.youauth.HomebaseApp
import id.homebase.api.youauth.ZkKeyStore
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

/** Chat's grants in the socket's handshake answer: their drive keys are open before the client hears it's connected. */
class HandshakeGrantsTest {
    private val appKey = ByteArrayUtil.getRndByteArray(16)
    private val driveKey = ByteArrayUtil.getRndByteArray(16)
    private val writeOnlyKey = ByteArrayUtil.getRndByteArray(32)
    private val chatDrive = Uuid.random()

    private val store = MemoryStore()
    private val steps = mutableListOf<String>()
    private var keyAtConnect: ByteArray? = null
    private val errors = mutableListOf<String>()
    private val logWriters = Logger.config.logWriterList

    private val chat = ChatSocketApp(HomebaseApp("chat", Uuid.random()), drives = emptyList(), EventBus(), resync = { steps += "$it starts over" })

    @BeforeTest
    fun setUp() {
        ZkKeyStore.storage = store
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.useServer(fetchGrant = { error("no server in this test") }, resync = { steps += "$it starts over later" })
        Logger.setLogWriters(object : LogWriter() {
            override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
                if (severity == Severity.Error) errors += message
            }
        })
    }

    @AfterTest
    fun reset() {
        Logger.setLogWriters(logWriters)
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

    private fun onlyTheAppKeyIsHeld() = assertEquals(setOf("zk_app_key"), store.values.keys, "nothing of the answer is taken in")

    @Test
    fun grantsInTheHandshakeAnswerOpenTheDriveKeysBeforeTheClientHearsItIsConnected() = runTest {
        connectWith(handshakeAnswer(grantsWithKey(chatDrive, driveKey, writeOnlyKey, appKey)))

        assertContentEquals(driveKey, keyAtConnect, "the sync the connect starts has the key")
        assertContentEquals(writeOnlyKey, ZkKeyStore.writeOnlyPrivateKey(chatDrive))
        assertEquals(listOf("$chatDrive starts over", "connected"), steps)
        assertEquals(emptyList(), errors)
    }

    @Test
    fun aHandshakeAnswerWithoutGrantsConnectsAndTakesNothingIn() = runTest {
        // The server's short answer to a version the client names has no permission context.
        val sameVersionAgain = """{"appId":"${Uuid.random()}","grantsVersion":"0123456789abcdef0123456789abcdef"}"""

        connectWith(handshakeAnswer(grants = null))
        connectWith(handshakeAnswer(sameVersionAgain))

        assertEquals(listOf("connected", "connected"), steps)
        assertNull(keyAtConnect)
        onlyTheAppKeyIsHeld()
        assertEquals(emptyList(), errors, "grants that aren't there are no failure")
    }

    @Test
    fun grantsTheAppCantReadAreLoggedOnceAndTheClientStillConnectsWithNothingTakenIn() = runTest {
        // A drive grant without its drive is no grant.
        val unreadable = """{"permissionContext":{"permissionGroups":[{"driveGrants":[{"hasStorageKey":true}]}]}}"""

        connectWith(handshakeAnswer(unreadable))

        assertEquals(listOf("connected"), steps)
        onlyTheAppKeyIsHeld()
        assertEquals(1, errors.size, "$errors")
    }

    // The socket is closed some steps after the key store is cleared: an answer handled in between is the last identity's.
    @Test
    fun aHandshakeAnswerHandledAfterASignOutIsTakenByNobody() = runTest {
        ZkKeyStore.clear()

        connectWith(handshakeAnswer(grantsWithKey(chatDrive, driveKey, writeOnlyKey, appKey)))

        assertEquals(emptyMap(), store.values, "the next sign-in doesn't start with this one's drives, locked")
        assertEquals(listOf("connected"), steps, "no drive starts over")
    }

    @Test
    fun aKeyTheDeviceHoldsAlreadyStartsNoDriveOver() = runTest {
        val answer = handshakeAnswer(grantsWithKey(chatDrive, driveKey, writeOnlyKey, appKey))
        connectWith(answer)
        steps.clear()

        connectWith(answer)

        assertEquals(listOf("connected"), steps)
    }
}
