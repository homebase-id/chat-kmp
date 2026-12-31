package id.homebase.api.youauth

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.FileDecryptionException
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.isTransientNetworkFailure
import id.homebase.api.share.ChatDriveKeys
import id.homebase.api.storage.KeyValueStore
import id.homebase.api.storage.SecureKeyValueStore
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.Json
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

/** The zero-knowledge keys this device holds: the app's key from sign-in, and the key of each zero-knowledge drive the app is granted. */
object ZkKeyStore : DriveKeys {
    private const val TAG = "ZkKeyStore"
    private const val APP_KEY = "zk_app_key"
    private const val DRIVE_KEYS = "zk_drive_keys"
    private const val WRITE_ONLY_KEYS = "zk_drive_write_only_keys"

    @Volatile var storage: KeyValueStore = SecureKeyValueStore
        set(value) {
            field = value
            drives = null
            writeOnlyKeys = null
            rereadAt = null
            failedRead = null
            signInKeysUnread = false
        }

    internal var timeSource: TimeSource = TimeSource.Monotonic

    @Volatile private var fetchGrant: suspend (isRecentFine: Boolean) -> SecurityContext = { error("ZkKeyStore.useServer wasn't called") }
    @Volatile private var resync: (Uuid) -> Unit = {}
    @Volatile private var forgetRecentGrant: () -> Unit = {}
    @Volatile private var rereadAt: TimeMark? = null
    @Volatile private var failedRead: Pair<TimeMark, Exception>? = null
    private val rereading = Mutex()

    // A read still in flight at sign-out must not bring the old identity's keys back.
    @Volatile private var generation = 0
    private val saving = SynchronizedObject()

    private class SignedOutDuringRead : IllegalStateException("Signed out while the drive keys were read")

    /** Any failed key read but a network one, which passes as it is: the server's answer to it isn't the upload's own. */
    class DriveKeysNotRead(cause: Exception) : Exception("The drive keys couldn't be read from the server: ${cause.message}", cause)

    /**
     * Set once per process at startup: [fetchGrant] throws its failure as it is; [resync] doesn't wait;
     * [forgetRecentGrant] drops the answer [fetchGrant] would give again when a recent one is fine.
     */
    fun useServer(fetchGrant: suspend (isRecentFine: Boolean) -> SecurityContext, resync: (Uuid) -> Unit, forgetRecentGrant: () -> Unit = {}) {
        this.fetchGrant = fetchGrant
        this.resync = resync
        this.forgetRecentGrant = forgetRecentGrant
    }

    // Every zero-knowledge drive granted to the app, with its key, or null when this device can't open it.
    @Volatile private var drives: Map<Uuid, ByteArray?>? = null

    // Read once per sealed file: kept in memory, not read back from secure storage each time.
    @Volatile private var writeOnlyKeys: Map<Uuid, ByteArray>? = null

    fun appKey(): ByteArray? = storage.get(APP_KEY)?.let(Base64::decode)

    // A sign-in's keys are read before the first one is handed out; memory only, so a restored session has none to read.
    @Volatile private var signInKeysUnread = false

    fun saveAppKey(key: ByteArray) {
        storage.put(APP_KEY, Base64.encode(key))
        signInKeysUnread = true
    }

    // One attempt, shared by everyone who asks meanwhile. A cancelled caller leaves it to the next.
    private suspend fun readAfterSignIn() {
        if (!signInKeysUnread) return
        withTimeoutOrNull(SIGN_IN_KEY_READ_LIMIT) { reread(isRecentFine = true) { signInKeysUnread } }
        signInKeysUnread = false
    }

    fun isZeroKnowledge(alias: Uuid): Boolean = alias in loadedDrives()

    /** The write-only private key (PKCS8) of the zero-knowledge drive [alias], which opens its sealed key headers. */
    fun writeOnlyPrivateKey(alias: Uuid): ByteArray? = loadedWriteOnlyKeys()[alias]

    /** The key of the zero-knowledge drive [alias], or null when it isn't one or this device can't open it. */
    fun driveKey(alias: Uuid): ByteArray? = loadedDrives()[alias]

    override suspend fun openingKey(alias: Uuid): ByteArray? {
        readAfterSignIn()
        return driveKey(alias)
    }

    override suspend fun sealedOpeningKey(alias: Uuid): ByteArray? {
        readAfterSignIn()
        return writeOnlyPrivateKey(alias)
    }

    override suspend fun isZeroKnowledgeDrive(alias: Uuid): Boolean {
        readAfterSignIn()
        return isZeroKnowledge(alias)
    }

    override suspend fun lockingKey(alias: Uuid): ByteArray? {
        val signIn = generation
        readAfterSignIn()
        if (!isZeroKnowledge(alias)) return null
        if (!fresh()) rereading.withLock {
            if (fresh()) return@withLock
            failedRead?.let { (at, e) -> if (at.elapsedNow() < FAILED_READ_HOLD) throw e }
            Logger.i(tag = TAG) { "Reading the drive keys from the server before locking a file on $alias" }
            readLocked()
        }
        // A sign-out during this call empties the store, which mustn't read as "ordinary drive".
        return synchronized(saving) {
            if (signIn != generation) throw DriveKeysNotRead(SignedOutDuringRead())
            if (isZeroKnowledge(alias)) driveKey(alias) ?: throw FileDecryptionException.NoDriveKey(alias) else null
        }
    }

    /** Null when the server's grant can't be read. [isRecentFine]: one read for something else seconds ago will do. */
    suspend fun reread(isRecentFine: Boolean = false): SecurityContext? = reread(isRecentFine) { true }

    // [stillWanted] is asked once the read before it is over.
    private suspend fun reread(isRecentFine: Boolean, stillWanted: () -> Boolean): SecurityContext? = try {
        rereading.withLock { if (stillWanted()) readLocked(isRecentFine) else null }
    } catch (e: CancellationException) {
        throw e
    } catch (e: DriveKeysNotRead) {
        if (e.cause is SignedOutDuringRead) Logger.i(tag = TAG) { e.cause!!.message!! }
        else Logger.e(throwable = e, tag = TAG) { e.message!! }
        null
    } catch (e: Exception) {
        Logger.e(throwable = e, tag = TAG) { "The drive keys couldn't be read from the server: ${e.message}" }
        null
    }

    private fun fresh() = rereadAt?.let { it.elapsedNow() < LOCKING_KEY_FRESH } == true

    private suspend fun readLocked(isRecentFine: Boolean = false): SecurityContext {
        val read = generation
        val context = try {
            fetchGrant(isRecentFine)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!e.isTransientNetworkFailure()) throw DriveKeysNotRead(e)
            synchronized(saving) { if (read == generation) failedRead = timeSource.markNow() to e }
            throw e
        }
        failedRead = null
        try {
            takeIn(context.permissionContext, read) { resync(it) }
        } catch (e: SignedOutDuringRead) {
            throw DriveKeysNotRead(e)
        }
        return context
    }

    /** The sign-in the keys held now belong to: another one after a sign-out. */
    internal val signIn: Int get() = generation

    /**
     * Takes in the grants a socket's handshake answer carries, as a read of them is taken in, with no request: their
     * drive keys are open when it returns, and [resync] has returned for each drive whose key arrived or changed. False
     * after a sign-out since [signIn], the one the socket was opened for. These and a read in flight are taken in as
     * they arrive: the last stands, also when it is the older answer. A recent answer kept from before is older than
     * grants that change what is held, and is forgotten.
     */
    suspend fun take(granted: PermissionContext, signIn: Int, resync: suspend (Uuid) -> Unit): Boolean = try {
        takeIn(granted, signIn, changed = forgetRecentGrant, resync)
        true
    } catch (e: SignedOutDuringRead) {
        Logger.i(tag = TAG) { e.message!! }
        false
    }

    private suspend fun takeIn(granted: PermissionContext, signIn: Int, changed: () -> Unit = {}, resync: suspend (Uuid) -> Unit) {
        // A drive's files read before its key arrived or changed were hidden or skipped, and the cursor is past them.
        openDriveKeys(granted, keep = { signIn == generation }, changed).forEach {
            Logger.i(tag = TAG) { "The key of zero-knowledge drive $it arrived or changed: syncing it again" }
            try {
                resync(it)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "Drive $it couldn't be synced again" }
            }
        }
    }

    private val locked = MutableStateFlow<Set<Uuid>>(emptySet())
    private val zeroKnowledge = MutableStateFlow<Set<Uuid>>(emptySet())

    /** The zero-knowledge drives this device can't open: it signed in before it could get the app's key. */
    val lockedDrives: StateFlow<Set<Uuid>>
        get() = locked.also { loadedDrives() }

    /** Every zero-knowledge drive granted to the app, whether or not this device can open it. */
    val zeroKnowledgeDrives: StateFlow<Set<Uuid>>
        get() = zeroKnowledge.also { loadedDrives() }

    private val changes = MutableStateFlow(0)

    /** Counts every change to a drive's keys; [zeroKnowledgeDrives] misses a changed key. */
    val keyChanges: StateFlow<Int> = changes

    /** What the notification extension needs; null when the Chat drive isn't private, or this device can't open it. */
    internal fun chatDriveKeys(): ChatDriveKeys? {
        val chat = SystemDriveConstants.chatDrive.alias
        return driveKey(chat)?.let { ChatDriveKeys(it, writeOnlyPrivateKey(chat)) }
    }

    /** Opens the drive keys [context] carries, locked with the app's key; returns the drives whose key arrived or changed. */
    suspend fun openDriveKeys(context: SecurityContext): Set<Uuid> = openDriveKeys(context.permissionContext, keep = { true })

    private suspend fun openDriveKeys(granted: PermissionContext, keep: () -> Boolean, changed: () -> Unit = {}): Set<Uuid> {
        val opened = openGrantedDriveKeys(granted, appKey())
        // Nothing is saved until every key is open, and not at all after a sign-out: clear() takes the same lock.
        // What arrived or changed is decided under it too, so two that save one after the other don't both say so.
        return synchronized(saving) {
            if (!keep()) throw SignedOutDuringRead()
            val before = loadedDrives()
            val drivesChanged = save(opened.drives)
            val writeOnlyChanged = saveWriteOnly(opened.writeOnly)
            rereadAt = timeSource.markNow()
            signInKeysUnread = false
            if (drivesChanged || writeOnlyChanged) {
                changes.value++
                changed()
            }
            opened.drives.filter { (alias, key) -> key != null && !(key contentEquals before[alias]) }.keys
        }
    }

    fun clear() {
        synchronized(saving) { forget() }
    }

    private fun forget() {
        storage.remove(APP_KEY)
        storage.remove(DRIVE_KEYS)
        storage.remove(WRITE_ONLY_KEYS)
        publish(emptyMap())
        writeOnlyKeys = emptyMap()
        rereadAt = null
        failedRead = null
        signInKeysUnread = false
        generation++
    }

    /** Whether they changed. */
    private fun saveWriteOnly(keys: Map<Uuid, ByteArray>): Boolean {
        val current = loadedWriteOnlyKeys()
        if (keys.keys == current.keys && keys.all { (alias, key) -> key contentEquals current[alias] }) return false
        if (keys.isEmpty()) storage.remove(WRITE_ONLY_KEYS)
        else storage.put(WRITE_ONLY_KEYS, Json.encodeToString(keys.entries.associate { (alias, key) -> alias.toString() to Base64.encode(key) }))
        writeOnlyKeys = keys
        return true
    }

    private fun loadedWriteOnlyKeys(): Map<Uuid, ByteArray> = writeOnlyKeys ?: run {
        val stored = storage.get(WRITE_ONLY_KEYS)?.let { Json.decodeFromString<Map<String, String>>(it) }.orEmpty()
        stored.entries.associate { (alias, key) -> Uuid.parse(alias) to Base64.decode(key) }.also { writeOnlyKeys = it }
    }

    /** Whether they changed. */
    private fun save(opened: Map<Uuid, ByteArray?>): Boolean {
        val current = loadedDrives()
        if (opened.keys == current.keys && opened.all { (alias, key) -> key contentEquals current[alias] }) return false
        storage.put(DRIVE_KEYS, Json.encodeToString(opened.entries.associate { (alias, key) -> alias.toString() to key?.let(Base64::encode) }))
        publish(opened)
        return true
    }

    private fun publish(loaded: Map<Uuid, ByteArray?>) {
        drives = loaded
        locked.value = loaded.filterValues { it == null }.keys
        zeroKnowledge.value = loaded.keys
    }

    private fun loadedDrives(): Map<Uuid, ByteArray?> = drives ?: run {
        val stored = storage.get(DRIVE_KEYS)?.let { Json.decodeFromString<Map<String, String?>>(it) }.orEmpty()
        stored.entries.associate { (alias, key) -> Uuid.parse(alias) to key?.let(Base64::decode) }.also(::publish)
    }
}
