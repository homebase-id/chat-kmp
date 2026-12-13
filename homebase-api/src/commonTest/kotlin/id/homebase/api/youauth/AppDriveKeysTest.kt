package id.homebase.api.youauth

import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NetworkException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.drives.FileDecryptionException
import id.homebase.api.client.drives.lockKeyHeader
import id.homebase.api.client.drives.open
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.crypto.EncryptionType
import id.homebase.api.crypto.ZkLock
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlin.uuid.Uuid

// A mini-app locks and opens its drive's files with the keys its own grant carries, opened with its own app key.
class AppDriveKeysTest {
    private val frodo = OdinId("frodo.dotyou.cloud")
    private val location = Uuid.random()
    private val ordinary = Uuid.random()
    private val appKey = ByteArrayUtil.getRndByteArray(16)
    private val driveKey = ByteArrayUtil.getRndByteArray(16)
    private val clock = TestTimeSource()
    private val session = AppSession(HomebaseApp("location", Uuid.random()))

    private var server: SecurityContext? = null
    private var refusal: Exception? = null
    private var reads = 0
    private val keys = AppDriveKeys(session, { reads++; refusal?.let { throw it }; server ?: throw NetworkException(IOException("unreachable")) }, clock)

    private suspend fun signIn(token: String, key: ByteArray = appKey) =
        session.show(AppSignIns(frodo, mapOf("location" to AppSignIn(token, Base64.encode(ByteArray(16) { 7 }), Base64.encode(key)))))

    private fun drive(alias: Uuid, zeroKnowledge: Boolean, locked: String?) = DriveGrant(
        permissionedDrive = PermissionedDrive(DriveReference(alias.toString(), Uuid.random().toString()), listOf(DrivePermission.Read, DrivePermission.Write)),
        isZeroKnowledge = zeroKnowledge,
        zkAppKeyEncryptedStorageKey = locked,
    )

    private suspend fun grant(key: ByteArray? = driveKey, lockedWith: ByteArray = appKey) = SecurityContext(
        CallerContext(securityLevel = "app"),
        PermissionContext(listOf(PermissionGroup(driveGrants = listOf(
            drive(location, zeroKnowledge = true, locked = key?.let { Base64.encode(ZkLock.lock(it, lockedWith)) }),
            drive(ordinary, zeroKnowledge = false, locked = null),
        )))),
    )

    @Test
    fun aFileIsLockedWithTheDriveKeyTheAppsOwnKeyOpensAndOpensAgainWithIt() = runTest {
        signIn("location-token")
        server = grant()

        val fileKey = KeyHeader.newRandom16()
        val locked = lockKeyHeader(fileKey, location, ByteArray(16), ByteArrayUtil.getRndByteArray(16), keys = keys)

        assertEquals(EncryptionType.ZkDrive, locked.type)
        assertEquals(fileKey, locked.open(location, SecureByteArray(ByteArray(16)), keys = keys))
        assertTrue(keys.isZeroKnowledgeDrive(location))
        assertFalse(keys.isZeroKnowledgeDrive(ordinary))
        assertNull(keys.lockingKey(ordinary), "an ordinary drive's files are locked with the shared secret")
    }

    @Test
    fun aGrantWithoutTheAppsCopyOfAPrivateDrivesKeyListsItLocked() = runTest {
        signIn("location-token")
        server = grant(key = null)

        assertFailsWith<FileDecryptionException.NoDriveKey> { keys.lockingKey(location) }
        assertEquals(setOf(location), keys.lockedDrives.first())

        // The owner console gave this sign-in the key: the next read finds it.
        server = grant()
        clock += 61.seconds
        keys.lockingKey(location)
        assertEquals(emptySet(), keys.lockedDrives.first())
    }

    @Test
    fun aNewSignInIsReadForItsOwnKeysBeforeTheOldOnesLockedDrivesGo() = runTest {
        signIn("location-token")
        server = grant(key = null)
        assertEquals(setOf(location), keys.lockedDrives.first())

        signIn("still-lacking")
        assertEquals(setOf(location), keys.lockedDrives.first(), "a sign-in again that brought no key still lacks it")

        server = grant()
        signIn("with-the-key")
        assertEquals(emptySet(), keys.lockedDrives.first())
    }

    @Test
    fun aSignInWhoseGrantWontReadLocksNothing() = runTest {
        signIn("location-token")
        assertEquals(emptySet(), keys.lockedDrives.first(), "nothing read yet locks nothing")

        server = grant(key = null)
        clock += 10.minutes
        keys.openingKey(location)
        server = null
        signIn("another-identity-offline")
        assertEquals(emptySet(), keys.lockedDrives.first(), "the last sign-in's answer isn't this one's")
    }

    @Test
    fun afterAReadThatFailedTheNextReadUnderTheSameSignInAnswers() = runTest {
        signIn("location-token")
        val answers = mutableListOf<Set<Uuid>>()
        val watching = backgroundScope.launch { keys.lockedDrives.collect { answers += it } }
        runCurrent()
        assertEquals(listOf(emptySet()), answers, "offline: nothing locked yet")

        // Back online, a backup run locks a file: the read it makes answers for the screen.
        server = grant(key = null)
        clock += 10.minutes
        assertFailsWith<FileDecryptionException.NoDriveKey> { keys.lockingKey(location) }
        runCurrent()
        assertEquals(listOf(emptySet(), setOf(location)), answers)
        watching.cancel()
    }

    @Test
    fun signedOutNothingIsLocked() = runTest {
        signIn("location-token")
        server = grant(key = null)
        assertEquals(setOf(location), keys.lockedDrives.first())

        session.forget()

        assertEquals(emptySet(), keys.lockedDrives.first())
    }

    @Test
    fun aGrantWithEveryKeyLocksNone() = runTest {
        signIn("location-token")
        server = grant()

        keys.openingKey(location)

        assertEquals(emptySet(), keys.lockedDrives.first())
    }

    @Test
    fun aKeyIsReadAgainAfterAMinuteBeforeAFileIsLockedButNotForOpening() = runTest {
        signIn("location-token")
        server = grant()
        keys.lockingKey(location)

        clock += 59.seconds
        keys.lockingKey(location)
        assertEquals(1, reads)

        clock += 2.seconds
        keys.openingKey(location)
        assertEquals(1, reads, "opening a file needs no fresh key")
        keys.lockingKey(location)
        assertEquals(2, reads)
    }

    // A drive made private since its keys were read: a new file there is locked with its key, never the shared secret.
    @Test
    fun aDriveMadePrivateSinceIsLockedWithItsKey() = runTest {
        signIn("location-token")
        server = SecurityContext(CallerContext(securityLevel = "app"), PermissionContext(listOf(PermissionGroup(driveGrants = listOf(drive(location, zeroKnowledge = false, locked = null))))))
        assertNull(keys.lockingKey(location))

        clock += 2.minutes
        server = grant()
        assertContentEquals(driveKey, keys.lockingKey(location))
    }

    // A sign-in again sets its token and then its app key: keys opened in between aren't kept for it.
    @Test
    fun keysOpenedWithAnotherAppKeyArentKept() = runTest {
        signIn("location-token")
        server = grant()
        keys.openingKey(location)

        val newAppKey = ByteArrayUtil.getRndByteArray(16)
        signIn("location-token", newAppKey)
        server = grant(lockedWith = newAppKey)
        assertContentEquals(driveKey, keys.openingKey(location))
        assertEquals(2, reads)
    }

    @Test
    fun aFailedReadIsHeldBrieflyNotRepeatedPerFile() = runTest {
        signIn("location-token")
        server = null

        repeat(3) { assertFailsWith<NetworkException> { keys.lockingKey(location) } }
        assertEquals(1, reads)

        clock += 11.seconds
        server = grant()
        assertContentEquals(driveKey, keys.lockingKey(location))
        assertEquals(2, reads)
    }

    @Test
    fun aFailureHeldForOneSignInIsntAnothersAnswer() = runTest {
        signIn("first-token")
        assertFailsWith<NetworkException> { keys.lockingKey(location) }

        signIn("second-token")
        server = grant()
        assertContentEquals(driveKey, keys.lockingKey(location))
    }

    // The server's answer to the key read isn't the upload's own: an upload mustn't be judged by it, nor is it held.
    @Test
    fun aRefusedKeyReadIsNamedAsOneAndAskedAgain() = runTest {
        signIn("location-token")
        refusal = NotFoundException()

        val failure = assertFailsWith<ZkKeyStore.DriveKeysNotRead> { keys.lockingKey(location) }
        assertTrue(failure.cause is NotFoundException)
        assertFailsWith<ZkKeyStore.DriveKeysNotRead> { keys.lockingKey(location) }
        assertEquals(2, reads)
    }

    @Test
    fun anotherSignInReadsItsOwnKeys() = runTest {
        signIn("first-token")
        server = grant()
        assertContentEquals(driveKey, keys.openingKey(location))

        val otherAppKey = ByteArrayUtil.getRndByteArray(16)
        val otherDriveKey = ByteArrayUtil.getRndByteArray(16)
        signIn("second-token", otherAppKey)
        server = grant(otherDriveKey, lockedWith = otherAppKey)

        assertContentEquals(otherDriveKey, keys.openingKey(location))
        assertEquals(2, reads)
    }

    @Test
    fun aDriveTheAppHasNoCopyForYetCantBeLockedOn() = runTest {
        signIn("location-token")
        server = grant(key = null)

        assertTrue(keys.isZeroKnowledgeDrive(location))
        assertFailsWith<FileDecryptionException.NoDriveKey> { keys.lockingKey(location) }
    }

    @Test
    fun withoutASignInNothingIsRead() = runTest {
        server = grant()

        assertFailsWith<AppNotSignedIn> { keys.lockingKey(location) }
        assertEquals(0, reads)
    }
}
