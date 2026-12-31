package id.homebase.api.client.drives

import id.homebase.api.MemoryStore
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NetworkException
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.crypto.ZkLock
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.youauth.CallerContext
import id.homebase.api.youauth.DriveGrant
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.DriveReference
import id.homebase.api.youauth.PermissionContext
import id.homebase.api.youauth.PermissionGroup
import id.homebase.api.youauth.PermissionedDrive
import id.homebase.api.youauth.SecurityContext
import id.homebase.api.youauth.ZkKeyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

// A sign-in brings the app's key but not the drives' keys: whoever asks for one first would find none.
@OptIn(ExperimentalCoroutinesApi::class)
class ZkSignInKeyReadTest {

    private val sharedSecret = ByteArrayUtil.getRndByteArray(16)
    private val appKey = ByteArrayUtil.getRndByteArray(16)
    private val driveKey = ByteArrayUtil.getRndByteArray(16)
    private val writeOnlyKey = ByteArrayUtil.getRndByteArray(185)
    private val chat = Uuid.random()

    private var server: suspend () -> SecurityContext = { throw NetworkException(IOException("unreachable")) }
    private var reads = 0

    @BeforeTest
    fun setUp() {
        ZkKeyStore.storage = MemoryStore()
        ZkKeyStore.useServer(fetchGrant = { reads++; server() }, resync = {})
    }

    @AfterTest
    fun reset() {
        ZkKeyStore.clear()
        ZkKeyStore.useServer(fetchGrant = { throw NetworkException(IOException("unreachable")) }, resync = {})
    }

    // Off the test's clock: opening a key waits on the browser's crypto on the web, which virtual time would run past.
    private fun inRealTime(test: suspend () -> Unit) = runTest { withContext(Dispatchers.Default) { test() } }

    private suspend fun grant() = SecurityContext(
        CallerContext(securityLevel = "app"),
        PermissionContext(listOf(PermissionGroup(driveGrants = listOf(DriveGrant(
            permissionedDrive = PermissionedDrive(DriveReference(chat.toString(), Uuid.random().toString()), listOf(DrivePermission.Read, DrivePermission.Write)),
            isZeroKnowledge = true,
            zkAppKeyEncryptedStorageKey = Base64.encode(ZkLock.lock(driveKey, appKey)),
            zkStorageKeyEncryptedWriteOnlyPrivateKey = Base64.encode(ZkLock.lock(writeOnlyKey, driveKey)),
        ))))),
    )

    private suspend fun signInWithTheServerAnswering() {
        val grant = grant()
        ZkKeyStore.saveAppKey(appKey)
        server = { grant }
    }

    @Test
    fun theFirstKeyAskedForAfterASignInIsReadFromTheServerFirst() = inRealTime {
        val asks = listOf<suspend () -> Unit>(
            { assertContentEquals(driveKey, ZkKeyStore.openingKey(chat)) },
            { assertContentEquals(writeOnlyKey, ZkKeyStore.sealedOpeningKey(chat)) },
            { assertContentEquals(driveKey, ZkKeyStore.lockingKey(chat)) },
            { assertTrue(ZkKeyStore.isZeroKnowledgeDrive(chat)) },
        )
        for (ask in asks) {
            ZkKeyStore.clear()
            reads = 0
            signInWithTheServerAnswering()

            ask()
            assertEquals(1, reads)

            asks.forEach { it() }
            assertEquals(1, reads, "the keys are held from then on")
        }
    }

    @Test
    fun aRestoredSessionReadsNothing() = inRealTime {
        val saved = MemoryStore()
        ZkKeyStore.storage = saved
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.openDriveKeys(grant())
        // The next run of the app: the same storage, and no sign-in.
        ZkKeyStore.storage = MemoryStore(saved.values.toMutableMap())

        assertContentEquals(driveKey, ZkKeyStore.openingKey(chat))
        assertContentEquals(writeOnlyKey, ZkKeyStore.sealedOpeningKey(chat))
        assertTrue(ZkKeyStore.isZeroKnowledgeDrive(chat))
        assertNull(ZkKeyStore.openingKey(Uuid.random()))
        assertEquals(0, reads)
    }

    @Test
    fun aReadThatNeverAnswersLetsTheCallerGoOnAfterTenSecondsAndIsNotTriedAgain() = runTest {
        ZkKeyStore.saveAppKey(appKey)
        server = { awaitCancellation() }

        assertNull(ZkKeyStore.openingKey(chat))
        assertEquals(10_000, currentTime)

        assertNull(ZkKeyStore.openingKey(chat))
        assertNull(ZkKeyStore.sealedOpeningKey(chat))
        assertEquals(10_000, currentTime)
        assertEquals(1, reads)
    }

    @Test
    fun aReadThatFailsIsNotTriedAgain() = runTest {
        ZkKeyStore.saveAppKey(appKey)

        repeat(2) { assertNull(ZkKeyStore.openingKey(chat)) }

        assertEquals(1, reads)
    }

    @Test
    fun callersAtTheSameTimeShareOneRead() = inRealTime {
        val grant = grant()
        val answer = CompletableDeferred<SecurityContext>()
        ZkKeyStore.saveAppKey(appKey)
        server = { answer.await() }

        // Undispatched: each is waiting, on the read or behind it, before the server answers.
        val callers = coroutineScope {
            val asking = List(3) { async(start = CoroutineStart.UNDISPATCHED) { ZkKeyStore.openingKey(chat) } }
            answer.complete(grant)
            asking.awaitAll()
        }

        callers.forEach { assertContentEquals(driveKey, it) }
        assertEquals(1, reads)
    }

    @Test
    fun keysTheHandshakeBroughtFirstAreNotReadAgain() = inRealTime {
        ZkKeyStore.saveAppKey(appKey)

        assertTrue(ZkKeyStore.take(grant().permissionContext, ZkKeyStore.signIn) {})

        assertContentEquals(driveKey, ZkKeyStore.openingKey(chat))
        assertEquals(0, reads)
    }

    @Test
    fun aCallerCancelledDuringTheReadLeavesItToTheNext() = inRealTime {
        val grant = grant()
        ZkKeyStore.saveAppKey(appKey)
        server = { awaitCancellation() }
        coroutineScope { launch(start = CoroutineStart.UNDISPATCHED) { ZkKeyStore.openingKey(chat) }.cancelAndJoin() }

        server = { grant }

        assertContentEquals(driveKey, ZkKeyStore.openingKey(chat))
        assertEquals(2, reads)
    }

    @Test
    fun aReaderCancelledDuringTheReadComesOutCancelledNotAsAFileThatDoesntOpen() = runTest {
        val file = OdinSystemSerializer.deserialize<ServerFile>(chatFile())
        ZkKeyStore.saveAppKey(appKey)
        server = { awaitCancellation() }
        var failure: Throwable? = null

        launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                file.asHomebaseFile(SecureByteArray(sharedSecret))
            } catch (e: Throwable) {
                failure = e
            }
        }.cancelAndJoin()

        assertIs<CancellationException>(failure)
    }

    private suspend fun chatFile(): String {
        val fileKey = KeyHeader.newRandom16()
        val keyHeader = EncryptedKeyHeader.encryptKeyHeaderAes(fileKey, fileKey.iv, SecureByteArray(driveKey.copyOf()))
        return """
            {
              "fileId": "${Uuid.random()}", "driveId": "$chat", "fileState": "active", "fileSystemType": "standard",
              "sharedSecretEncryptedKeyHeader": { "encryptionVersion": 1, "type": "zkDrive", "iv": "${Base64.encode(keyHeader.iv)}", "encryptedAesKey": "${Base64.encode(keyHeader.encryptedAesKey)}" },
              "fileMetadata": { "isEncrypted": true, "versionTag": "${Uuid.random()}", "appData": { "uniqueId": "${Uuid.random()}", "fileType": 1, "content": "${Base64.encode(fileKey.encryptDataAes("hello".encodeToByteArray()))}" } },
              "serverMetadata": {}
            }
        """
    }
}
