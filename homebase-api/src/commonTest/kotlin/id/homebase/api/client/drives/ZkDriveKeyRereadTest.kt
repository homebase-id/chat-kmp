package id.homebase.api.client.drives

import id.homebase.api.MemoryStore
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NetworkException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.ServerException
import id.homebase.api.client.isTransientNetworkFailure
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.crypto.EncryptionType
import id.homebase.api.crypto.ZkLock
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.realWait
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.io.IOException
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

// A drive made again gets a new key; a device that locks a new file with the key it saved before writes a file nobody
// with the current key can open, and the server can't tell.
@OptIn(ExperimentalCoroutinesApi::class)
class ZkDriveKeyRereadTest {

    private val sharedSecret = ByteArrayUtil.getRndByteArray(16)
    private val appKey = ByteArrayUtil.getRndByteArray(16)
    private val oldKey = ByteArrayUtil.getRndByteArray(16)
    private val newKey = ByteArrayUtil.getRndByteArray(16)
    private val photos = Uuid.random()
    private val clock = TestTimeSource()

    // What the server's grant says now; null when it can't be reached.
    private var server: SecurityContext? = null
    private var reads = 0
    private val resynced = mutableListOf<Uuid>()

    private fun unreachable() = NetworkException(IOException("unreachable"))

    @BeforeTest
    fun setUp() {
        ZkKeyStore.storage = MemoryStore()
        ZkKeyStore.timeSource = clock
        ZkKeyStore.useServer(fetchGrant = { reads++; server ?: throw unreachable() }, resync = { resynced += it })
    }

    @AfterTest
    fun reset() {
        ZkKeyStore.clear()
        ZkKeyStore.timeSource = TimeSource.Monotonic
        ZkKeyStore.useServer(fetchGrant = { throw unreachable() }, resync = {})
    }

    private suspend fun grant(key: ByteArray?, zeroKnowledge: Boolean = true, writeOnlyKey: ByteArray? = null) = SecurityContext(
        CallerContext(securityLevel = "app"),
        PermissionContext(listOf(PermissionGroup(driveGrants = listOf(DriveGrant(
            permissionedDrive = PermissionedDrive(DriveReference(photos.toString(), Uuid.random().toString()), listOf(DrivePermission.Read, DrivePermission.Write)),
            isZeroKnowledge = zeroKnowledge,
            zkAppKeyEncryptedStorageKey = key?.let { Base64.encode(ZkLock.lock(it, appKey)) },
            zkStorageKeyEncryptedWriteOnlyPrivateKey = if (key != null && writeOnlyKey != null) Base64.encode(ZkLock.lock(writeOnlyKey, key)) else null,
        ))))),
    )

    private suspend fun savedFromAnEarlierRun(key: ByteArray) {
        val saved = MemoryStore()
        ZkKeyStore.storage = saved
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.openDriveKeys(grant(key))
        ZkKeyStore.storage = MemoryStore(saved.values.toMutableMap())
        resynced.clear()
    }

    private suspend fun lockNewFile(fileKey: KeyHeader = KeyHeader.newRandom16()) =
        fileKey to lockKeyHeader(fileKey, photos, sharedSecret, ByteArrayUtil.getRndByteArray(16))

    private suspend fun opensWith(locked: Pair<KeyHeader, EncryptedKeyHeader>, key: ByteArray): Boolean = runCatching {
        locked.second.decryptAesToKeyHeader(SecureByteArray(key)) == locked.first
    }.getOrDefault(false)

    @Test
    fun aKeySavedInAnEarlierRunIsReadFromTheServerBeforeANewFileIsLockedWithIt() = runTest {
        savedFromAnEarlierRun(oldKey)
        server = grant(newKey)

        val locked = lockNewFile()

        assertTrue(opensWith(locked, newKey), "locked with the drive's current key")
        assertEquals(EncryptionType.ZkDrive, locked.second.type)
        assertEquals(1, reads)
    }

    @Test
    fun aKeyReadMoreThanAMinuteAgoIsReadAgain() = runTest {
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.openDriveKeys(grant(oldKey))
        server = grant(newKey)

        clock += 59.seconds
        assertTrue(opensWith(lockNewFile(), oldKey), "within the minute the key read then holds")
        assertEquals(0, reads)

        clock += 2.seconds
        assertTrue(opensWith(lockNewFile(), newKey))
        assertEquals(1, reads)
    }

    @Test
    fun filesLockedAtTheSameTimeShareOneRead() = runTest {
        savedFromAnEarlierRun(oldKey)
        val answer = CompletableDeferred<SecurityContext>()
        ZkKeyStore.useServer(fetchGrant = { reads++; answer.await() }, resync = {})

        val locks = List(3) { async { lockNewFile() } }
        yield()
        answer.complete(grant(newKey))

        assertTrue(locks.awaitAll().all { opensWith(it, newKey) })
        assertEquals(1, reads)
    }

    @Test
    fun filesWaitingOnAReadThatFailsShareItsFailure() = runTest {
        savedFromAnEarlierRun(oldKey)
        val answer = CompletableDeferred<SecurityContext>()
        ZkKeyStore.useServer(fetchGrant = { reads++; answer.await() }, resync = {})

        val locks = List(3) { async { runCatching { lockNewFile() } } }
        yield()
        answer.completeExceptionally(unreachable())

        assertTrue(locks.awaitAll().all { it.exceptionOrNull() is NetworkException })
        assertEquals(1, reads, "one timeout, not one per file")
    }

    @Test
    fun filesLockedOneAfterAnotherShareAFailureForTenSeconds() = runTest {
        savedFromAnEarlierRun(oldKey)

        repeat(3) { assertFailsWith<NetworkException> { lockNewFile() } }
        assertEquals(1, reads)

        clock += 11.seconds
        server = grant(newKey)
        assertTrue(opensWith(lockNewFile(), newKey))
        assertEquals(2, reads)
    }

    @Test
    fun whenTheServerCantBeReachedTheSavedKeyIsNotUsed() = runTest {
        savedFromAnEarlierRun(oldKey)

        val failure = assertFailsWith<NetworkException> { lockNewFile() }

        assertTrue(failure.isTransientNetworkFailure(), "the upload stays queued and is retried")
    }

    @Test
    fun aServerErrorIsThrownAsItIsNotAsANetworkFailure() = runTest {
        savedFromAnEarlierRun(oldKey)
        ZkKeyStore.useServer(fetchGrant = { throw ServerException(500, null, null) }, resync = {})

        val failure = assertFailsWith<ZkKeyStore.DriveKeysNotRead> { lockNewFile() }

        assertTrue(failure.cause is ServerException)
        assertEquals(false, failure.isTransientNetworkFailure(), "the outbox charges it rather than stall every upload")
    }

    @Test
    fun aServerAnswerIsNotHeldLikeANetworkFailure() = runTest {
        savedFromAnEarlierRun(oldKey)
        ZkKeyStore.useServer(fetchGrant = { reads++; throw ServerException(500, null, null) }, resync = {})
        assertFailsWith<ZkKeyStore.DriveKeysNotRead> { lockNewFile() }

        ZkKeyStore.useServer(fetchGrant = { reads++; grant(newKey) }, resync = {})
        assertTrue(opensWith(lockNewFile(), newKey), "the server answered: the next file reads again")
        assertEquals(2, reads)
    }

    @Test
    fun aNotFoundFromTheKeyReadIsNotTakenForTheUploadsOwnAnswer() = runTest {
        savedFromAnEarlierRun(oldKey)
        ZkKeyStore.useServer(fetchGrant = { throw NotFoundException() }, resync = {})

        val failure = assertFailsWith<ZkKeyStore.DriveKeysNotRead> { lockNewFile() }

        assertTrue(failure.cause is NotFoundException, "the outbox would drop an upload for its own 404")
    }

    // This device signed in before the drive was private, so it holds no app key for the key copy the server keeps.
    @Test
    fun aDrivePrivateSinceThisDeviceSignedInShowsAsLockedOnlyOnceTheGrantsAreReadAgain() = runTest {
        server = grant(newKey)
        assertEquals(emptySet(), ZkKeyStore.lockedDrives.value)
        assertNull(ZkKeyStore.driveKey(photos))

        ZkKeyStore.reread()

        assertEquals(setOf(photos), ZkKeyStore.lockedDrives.value)
    }

    @Test
    fun aDriveWhoseKeyTheGrantNoLongerCarriesFailsWithNoDriveKey() = runTest {
        savedFromAnEarlierRun(oldKey)
        server = grant(null)

        assertFailsWith<FileDecryptionException.NoDriveKey> { lockNewFile() }
        assertEquals(setOf(photos), ZkKeyStore.lockedDrives.value, "it asks to sign in again")
    }

    @Test
    fun aDriveMadeAgainAsAnOrdinaryOneIsLockedWithTheSharedSecret() = runTest {
        savedFromAnEarlierRun(oldKey)
        server = grant(null, zeroKnowledge = false)

        val (fileKey, locked) = lockNewFile()

        assertEquals(EncryptionType.Aes, locked.type)
        assertEquals(fileKey, locked.open(photos, SecureByteArray(sharedSecret)))
    }

    @Test
    fun aReadThatEndsAfterSignOutDoesNotBringTheKeysBack() = runTest {
        savedFromAnEarlierRun(oldKey)
        val answer = CompletableDeferred<SecurityContext>()
        ZkKeyStore.useServer(fetchGrant = { answer.await() }, resync = {})

        val lock = async { runCatching { lockNewFile() } }
        yield()
        ZkKeyStore.clear()
        answer.complete(grant(newKey))

        assertTrue(lock.await().exceptionOrNull() is ZkKeyStore.DriveKeysNotRead, "not the photo's or the upload's failure")
        assertEquals(null, ZkKeyStore.driveKey(photos))
        assertEquals(false, ZkKeyStore.isZeroKnowledge(photos))
    }

    // The grants request at connect is in flight when the socket's handshake answer brings the same grants.
    @Test
    fun aReadThatBringsTheKeyAHandshakeBroughtBeforeItDoesNotSyncTheDriveAgain() = runTest {
        ZkKeyStore.saveAppKey(appKey)
        val answer = CompletableDeferred<SecurityContext>()
        ZkKeyStore.useServer(fetchGrant = { answer.await() }, resync = { resynced += it })
        val read = async { ZkKeyStore.reread() }
        yield()

        val startedOver = mutableListOf<Uuid>()
        assertTrue(ZkKeyStore.take(grant(newKey).permissionContext, ZkKeyStore.signIn) { startedOver += it })
        answer.complete(grant(newKey))
        read.await()

        assertContentEquals(newKey, ZkKeyStore.driveKey(photos))
        assertEquals(listOf(photos), startedOver, "the drive starts over once, for the handshake")
        assertEquals(emptyList(), resynced)
    }

    // The server's answer of seconds ago is older than a handshake's grants that differ from what the device held.
    @Test
    fun aHandshakesGrantsThatChangeTheKeysForgetTheRecentAnswerAndOnesThatChangeNothingKeepIt() = runTest {
        ZkKeyStore.saveAppKey(appKey)
        var forgotten = 0
        ZkKeyStore.useServer(fetchGrant = { server!! }, resync = {}, forgetRecentGrant = { forgotten++ })
        val signIn = ZkKeyStore.signIn

        ZkKeyStore.take(grant(newKey).permissionContext, signIn) {}
        assertEquals(1, forgotten, "a key arrived")

        ZkKeyStore.take(grant(newKey).permissionContext, signIn) {}
        assertEquals(1, forgotten, "the same grants again: a start makes no request for them")

        ZkKeyStore.take(grant(null).permissionContext, signIn) {}
        assertEquals(2, forgotten, "a key went")

        server = grant(oldKey)
        ZkKeyStore.reread()
        assertEquals(2, forgotten, "a read's own answer is the recent one")
    }

    @Test
    fun aResyncThatFailsDoesNotFailTheRead() = runTest {
        savedFromAnEarlierRun(oldKey)
        server = grant(newKey)
        ZkKeyStore.useServer(fetchGrant = { server!! }, resync = { error("no sync here") })

        assertTrue(opensWith(lockNewFile(), newKey))
    }

    @Test
    fun aDriveWhoseKeyChangedIsSyncedAgainFromTheStart() = runTest {
        savedFromAnEarlierRun(oldKey)

        server = grant(oldKey)
        ZkKeyStore.reread()
        assertEquals(emptyList(), resynced, "the same key reads nothing again")

        server = grant(newKey)
        ZkKeyStore.reread()
        assertEquals(listOf(photos), resynced, "files the old key couldn't open were skipped")
    }

    @Test
    fun aDriveWhoseKeyChangedWhenAFileWasLockedIsSyncedAgainToo() = runTest {
        savedFromAnEarlierRun(oldKey)
        server = grant(newKey)

        lockNewFile()

        assertEquals(listOf(photos), resynced)
    }

    @Test
    fun aKeyThatArrivesIsSyncedAgainAsBefore() = runTest {
        savedFromAnEarlierRun(oldKey)
        server = grant(null)
        ZkKeyStore.reread()
        assertNotEquals(emptySet(), ZkKeyStore.lockedDrives.value)

        server = grant(newKey)
        ZkKeyStore.reread()

        assertEquals(listOf(photos), resynced)
    }

    // ---------- after a sign-in: the app's key is new, and the drives' keys haven't been read ----------

    private val writeOnlyKey = ByteArrayUtil.getRndByteArray(185)

    // Off the test's clock where a key is opened: on the web that waits on the browser's crypto, which virtual time would run past.
    @Test
    fun theFirstKeyAskedForAfterASignInIsReadFromTheServerFirst() = runTest {
        realWait {
            val asks = listOf<suspend () -> Unit>(
                { assertContentEquals(newKey, ZkKeyStore.openingKey(photos)) },
                { assertContentEquals(writeOnlyKey, ZkKeyStore.sealedOpeningKey(photos)) },
                { assertContentEquals(newKey, ZkKeyStore.lockingKey(photos)) },
                { assertTrue(ZkKeyStore.isZeroKnowledgeDrive(photos)) },
            )
            for (ask in asks) {
                ZkKeyStore.clear()
                reads = 0
                ZkKeyStore.saveAppKey(appKey)
                server = grant(newKey, writeOnlyKey = writeOnlyKey)

                ask()
                assertEquals(1, reads)

                asks.forEach { it() }
                assertEquals(1, reads, "the keys are held from then on")
            }
        }
    }

    @Test
    fun aRestoredSessionReadsNothing() = runTest {
        savedFromAnEarlierRun(newKey)

        assertContentEquals(newKey, ZkKeyStore.openingKey(photos))
        assertEquals(0, reads)
    }

    @Test
    fun aReadThatNeverAnswersLetsTheCallerGoOnAfterTenSecondsAndIsNotTriedAgain() = runTest {
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.useServer(fetchGrant = { reads++; awaitCancellation() }, resync = {})

        assertNull(ZkKeyStore.openingKey(photos))
        assertEquals(10_000, currentTime)

        assertNull(ZkKeyStore.openingKey(photos))
        assertNull(ZkKeyStore.sealedOpeningKey(photos))
        assertEquals(10_000, currentTime)
        assertEquals(1, reads)
    }

    @Test
    fun aReadThatFailsAfterASignInIsNotTriedAgain() = runTest {
        ZkKeyStore.saveAppKey(appKey)

        repeat(2) { assertNull(ZkKeyStore.openingKey(photos)) }

        assertEquals(1, reads)
    }

    @Test
    fun keysAskedForAtTheSameTimeAfterASignInShareOneRead() = runTest {
        val grant = grant(newKey)
        val answer = CompletableDeferred<SecurityContext>()
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.useServer(fetchGrant = { reads++; answer.await() }, resync = {})

        val keys = realWait {
            coroutineScope {
                // Undispatched: each is waiting, on the read or behind it, before the server answers.
                val asking = List(3) { async(start = CoroutineStart.UNDISPATCHED) { ZkKeyStore.openingKey(photos) } }
                answer.complete(grant)
                asking.awaitAll()
            }
        }

        keys.forEach { assertContentEquals(newKey, it) }
        assertEquals(1, reads)
    }

    @Test
    fun keysAHandshakeBroughtAfterASignInAreNotReadAgain() = runTest {
        ZkKeyStore.saveAppKey(appKey)

        assertTrue(ZkKeyStore.take(grant(newKey).permissionContext, ZkKeyStore.signIn) {})

        assertContentEquals(newKey, ZkKeyStore.openingKey(photos))
        assertEquals(0, reads)
    }

    @Test
    fun aCallerCancelledDuringTheReadAfterASignInLeavesItToTheNext() = runTest {
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.useServer(fetchGrant = { reads++; awaitCancellation() }, resync = {})
        launch(start = CoroutineStart.UNDISPATCHED) { ZkKeyStore.openingKey(photos) }.cancelAndJoin()

        val grant = grant(newKey)
        ZkKeyStore.useServer(fetchGrant = { reads++; grant }, resync = {})

        assertContentEquals(newKey, realWait { ZkKeyStore.openingKey(photos) })
        assertEquals(2, reads)
    }

    @Test
    fun aSignOutDuringTheReadAfterASignInFailsTheLockRatherThanReadAsAnOrdinaryDrive() = runTest {
        val grant = grant(newKey)
        val answer = CompletableDeferred<SecurityContext>()
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.useServer(fetchGrant = { answer.await() }, resync = {})

        val lock = realWait {
            coroutineScope {
                val locking = async(start = CoroutineStart.UNDISPATCHED) { runCatching { ZkKeyStore.lockingKey(photos) } }
                ZkKeyStore.clear()
                answer.complete(grant)
                locking.await()
            }
        }

        assertIs<ZkKeyStore.DriveKeysNotRead>(lock.exceptionOrNull())
    }

    @Test
    fun aReaderCancelledDuringTheReadAfterASignInComesOutCancelledNotAsAFileThatDoesntOpen() = runTest {
        val file = OdinSystemSerializer.deserialize<ServerFile>(
            """
            {
              "fileId": "${Uuid.random()}", "driveId": "$photos", "fileState": "active", "fileSystemType": "standard",
              "sharedSecretEncryptedKeyHeader": { "encryptionVersion": 1, "type": "zkDrive", "iv": "${Base64.encode(ByteArray(16))}", "encryptedAesKey": "${Base64.encode(ByteArray(48))}" },
              "fileMetadata": { "isEncrypted": true, "appData": { "fileType": 1 } },
              "serverMetadata": {}
            }
            """,
        )
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.useServer(fetchGrant = { awaitCancellation() }, resync = {})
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
}
