package id.homebase.api.youauth

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.FileDecryptionException
import id.homebase.api.client.isTransientNetworkFailure
import id.homebase.api.crypto.ZkLock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

/** The zero-knowledge keys one app holds on this device: each granted drive's key, opened with that app's own key. */
interface DriveKeys {
    /**
     * Locks key headers on [alias]; null when it isn't zero knowledge. A key is read from the server within the minute:
     * a held one may be out of date. Chat's own store trusts its list of private drives, read again at every connect.
     */
    suspend fun lockingKey(alias: Uuid): ByteArray?

    /** Opens key headers locked with [alias]'s key; null when this device can't. */
    suspend fun openingKey(alias: Uuid): ByteArray?

    /** [alias]'s write-only private key (PKCS8), which opens key headers sealed to the drive. */
    suspend fun sealedOpeningKey(alias: Uuid): ByteArray?

    suspend fun isZeroKnowledgeDrive(alias: Uuid): Boolean
}

// A drive made again has a new key, and the server can't tell a file locked with the old one.
internal val LOCKING_KEY_FRESH = 1.minutes

// Files locked one after another while the network fails share one failure, not a timeout each.
internal val FAILED_READ_HOLD = 10.seconds

// How long the first key asked for after a sign-in waits for the read of that sign-in's keys.
internal val SIGN_IN_KEY_READ_LIMIT = 10.seconds

internal class OpenedDriveKeys(val drives: Map<Uuid, ByteArray?>, val writeOnly: Map<Uuid, ByteArray>)

/** Every zero-knowledge drive [granted], with its key opened by [appKey] (null: no copy for this app yet), and their write-only keys. */
internal suspend fun openGrantedDriveKeys(granted: PermissionContext, appKey: ByteArray?): OpenedDriveKeys {
    val drives = granted.driveGrants
        // A write-only grant gets no copy however often the device signs in: it isn't locked, it deposits.
        .filter { it.zkAppKeyEncryptedStorageKey != null || (it.isZeroKnowledge && DrivePermission.Read in it.permissionedDrive.permission) }
        .associate { grant ->
            val alias = Uuid.parse(grant.permissionedDrive.drive.alias)
            // A zero-knowledge drive the app has no copy for yet stays locked until a sign-in brings one.
            alias to grant.zkAppKeyEncryptedStorageKey?.let { locked -> appKey?.let { openLocked(alias, locked, it, "this device's app key") } }
        }
    val writeOnly = granted.driveGrants.mapNotNull { grant ->
        val locked = grant.zkStorageKeyEncryptedWriteOnlyPrivateKey ?: return@mapNotNull null
        val alias = Uuid.parse(grant.permissionedDrive.drive.alias)
        val driveKey = drives[alias] ?: return@mapNotNull null
        openLocked(alias, locked, driveKey, "its drive key")?.let { alias to it }
    }.toMap()
    return OpenedDriveKeys(drives, writeOnly)
}

private suspend fun openLocked(alias: Uuid, locked: String, key: ByteArray, keyName: String): ByteArray? =
    try {
        ZkLock.open(Base64.decode(locked), key)
    } catch (e: Exception) {
        Logger.e(throwable = e, tag = "DriveKeys") { "A key of zero-knowledge drive $alias didn't open with $keyName" }
        null
    }

/**
 * A mini-app's own drive keys, read with its own token and opened with its own key from [session]; held in memory
 * only, for the sign-in they were read under, and read again when that changes.
 */
class AppDriveKeys(
    private val session: AppSession,
    private val fetchGrant: suspend () -> SecurityContext,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) : DriveKeys {
    // The sign-in they were read under: its token and the app key that opened them, which a sign-in again replaces one after the other.
    private class Held(val token: String, val appKey: ByteArray, val at: TimeMark, val keys: OpenedDriveKeys)

    private class Failed(val token: String, val at: TimeMark, val failure: Exception)

    @Volatile private var held: Held? = null
    @Volatile private var failedRead: Failed? = null
    private val reading = Mutex()

    private class Locked(val token: String, val drives: Set<Uuid>)

    private val locked = MutableStateFlow<Locked?>(null)

    /**
     * The private drives the sign-in's grant gave this app no key for, as [ZkKeyStore.lockedDrives]: only a new sign-in
     * brings them. Each sign-in's grant is read for it before it answers; one that won't read locks nothing.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val lockedDrives: Flow<Set<Uuid>> = session.signIn.flatMapLatest { token ->
        if (token == null) return@flatMapLatest flowOf(emptySet())
        flow {
            try {
                read(fresh = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Unknown, as before any read: an earlier sign-in's answer may be another identity's, or the one this replaced.
                emit(emptySet())
            }
            emitAll(locked.mapNotNull { read -> read?.takeIf { it.token == token }?.drives })
        }
    }.distinctUntilChanged()

    // Always fresh, also to find a drive isn't zero knowledge: one made private since keeps no file readable to the server.
    override suspend fun lockingKey(alias: Uuid): ByteArray? {
        val keys = read(fresh = true)
        if (alias !in keys.drives) return null
        return keys.drives[alias] ?: throw FileDecryptionException.NoDriveKey(alias)
    }

    override suspend fun openingKey(alias: Uuid): ByteArray? = read(fresh = false).drives[alias]

    override suspend fun sealedOpeningKey(alias: Uuid): ByteArray? = read(fresh = false).writeOnly[alias]

    override suspend fun isZeroKnowledgeDrive(alias: Uuid): Boolean = alias in read(fresh = false).drives

    private suspend fun read(fresh: Boolean): OpenedDriveKeys {
        current(fresh)?.let { return it }
        return reading.withLock {
            current(fresh) ?: run {
                // The last sign-in's keys aren't kept once it's gone or replaced.
                held?.let { if (!isCurrent(it.token, it.appKey)) held = null }
                val token = session.credentials.getActiveCredentials()?.clientAccessToken ?: throw AppNotSignedIn(session.app.slug)
                val appKey = session.appKey ?: throw AppNotSignedIn(session.app.slug)
                failedRead?.let { if (it.token == token && it.at.elapsedNow() < FAILED_READ_HOLD) throw it.failure }
                val grant = try {
                    fetchGrant()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // As ZkKeyStore: the server's answer to the key read isn't the upload's own, and only a network failure is held.
                    if (!e.isTransientNetworkFailure()) throw ZkKeyStore.DriveKeysNotRead(e)
                    failedRead = Failed(token, timeSource.markNow(), e)
                    throw e
                }
                failedRead = null
                val keys = openGrantedDriveKeys(grant.permissionContext, appKey)
                // A sign-out or another sign-in while the grant was read: these keys aren't the session's now.
                if (!isCurrent(token, appKey)) throw AppNotSignedIn(session.app.slug)
                held = Held(token, appKey, timeSource.markNow(), keys)
                locked.value = Locked(token, keys.drives.filterValues { it == null }.keys)
                keys
            }
        }
    }

    /** Read again on next use: the owner console may have just given this sign-in a drive it lacked. */
    suspend fun forget() = reading.withLock {
        held = null
        failedRead = null
    }

    private suspend fun current(fresh: Boolean): OpenedDriveKeys? {
        val now = held ?: return null
        if (!isCurrent(now.token, now.appKey)) return null
        if (fresh && now.at.elapsedNow() >= LOCKING_KEY_FRESH) return null
        return now.keys
    }

    private suspend fun isCurrent(token: String, appKey: ByteArray) =
        session.credentials.getActiveCredentials()?.clientAccessToken == token && session.appKey?.contentEquals(appKey) == true
}

/** The app [clientId] isn't signed in on this device: its work waits for a sign-in. */
class AppNotSignedIn(val clientId: String, cause: Throwable? = null) : IllegalStateException("$clientId isn't signed in on this device", cause)
