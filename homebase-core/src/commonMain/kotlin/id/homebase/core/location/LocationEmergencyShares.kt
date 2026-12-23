package id.homebase.core.location

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.OdinApiException
import id.homebase.api.client.connections.AppCircleKeys
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.connections.MemberDriveKey
import id.homebase.api.client.connections.memberDriveKeys
import id.homebase.api.client.connections.mySealedCircleKey
import id.homebase.api.client.connections.newFileShareRow
import id.homebase.api.client.connections.points
import id.homebase.api.client.connections.shareRow
import id.homebase.api.client.connections.grantsReadable
import id.homebase.api.client.connections.withDriveGrant
import id.homebase.api.client.drives.query.forEachPage
import id.homebase.api.client.drives.ExternalFileKey
import id.homebase.api.client.drives.FileDecryptionException
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.shares.DriveShareProvider
import id.homebase.api.client.drives.shares.ShareRequest
import id.homebase.api.client.drives.shares.ShareRow
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.common.time.UnixTimeUtcRange
import id.homebase.api.crypto.ShareKeys
import id.homebase.api.crypto.ZkOpenException
import id.homebase.api.storage.KeyValueStore
import id.homebase.api.storage.SecureKeyValueStore
import id.homebase.api.youauth.AppClients
import id.homebase.api.youauth.AppNotSignedIn
import id.homebase.api.youauth.DrivePermission
import id.homebase.core.config.EMERGENCY_LOCATION_CIRCLE_ID
import id.homebase.core.config.LOCATION_APP
import id.homebase.core.config.LOCATION_DRIVE_SLUG
import id.homebase.core.config.locationLabeledDrive
import id.homebase.core.ui.screens.location.model.LOCATION_DEVICE_FILE_TYPE
import id.homebase.core.ui.screens.location.model.LOCATION_TRACK_FILE_TYPE
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.uuid.Uuid

/** What a new Location file is sent with: the app whose token sends it (null: Chat's), and its share rows. */
data class LocationFileSharing(val app: String? = null, val globalTransitId: Uuid? = null, val shares: List<ShareRequest>? = null)

/**
 * The Location app's side of Private Share, on its own token: its Emergency Location Access circle reads the drive
 * only through the time-boxed read, its key is sealed to each member's own Location drive, and the Location files
 * carry a Read share row for it.
 */
class LocationEmergencyShares(
    apps: AppClients,
    // Chat's: it reads the circle, which the Location app may change but not read.
    private val connections: ConnectionNetworkProvider,
    private val scope: CoroutineScope,
    // A sign-in again may bring the key of a drive just made private: its contacts are sealed to and its days shared.
    signedInAgain: Flow<Unit> = emptyFlow(),
    // The circle key per identity, so a flush in a process woken in the background (an emergency-locate push) has it.
    private val store: KeyValueStore = SecureKeyValueStore,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val location = apps.of(LOCATION_APP.slug)
    private val session = location.session
    private val asLocation = location.connections
    private val shareKeys = location.shareKeys
    private val circleKeys = AppCircleKeys(shareKeys) { session.appKey ?: throw AppNotSignedIn(session.app.slug) }
    private val shares = location.driveShares
    private val peer = location.peerQuery

    private val settingUp = Mutex()
    private val upkeeping = Mutex()
    // A full upkeep asked for while one is waiting or running would only repeat its peer calls: it's given that one.
    private val fullUpkeep = atomic<Job?>(null)
    // The sign-in the circle was last set up for: once per sign-in, not per file.
    private var setUpFor: String? = null
    // The identity's circle key as stored, read without the network or the setup lock.
    @Volatile private var keptKey: Pair<String, ByteArray>? = null
    // The sign-in the last 7 days were shared for.
    private var sharedFor: String? = null
    // Files sent without their row on the private drive, by uniqueId and when: each is shared once it has landed.
    private val owed = mutableMapOf<Uuid, Long>()
    private val owing = Mutex()
    // One warning per run of failures, not one per file.
    @Volatile private var warned = false

    private val waiting = MutableStateFlow<List<OdinId>>(emptyList())

    /** The emergency contacts [sealPending] couldn't seal to. */
    val waitingContacts: StateFlow<List<OdinId>> = waiting.asStateFlow()

    /**
     * For a new file whose key is [fileKey]. Throws only when the drive is private and this device has no key yet,
     * so the points wait for the sign-in that brings it; any other failure sends the file without a row, which
     * [upkeep] adds later.
     */
    suspend fun forNewFile(uniqueId: Uuid, fileKey: KeyHeader): LocationFileSharing {
        if (!session.ready()) return LocationFileSharing()
        val withoutRow = LocationFileSharing(app = session.app.slug)
        val circleKey = try {
            // Held answer first, so an ordinary drive costs no grant read per file; a private one is read within the minute.
            if (!location.driveKeys.isZeroKnowledgeDrive(DRIVE)) return withoutRow
            location.driveKeys.lockingKey(DRIVE) ?: return withoutRow
            // Only a circle already set up: setup goes to the network, which a flush on a background wake can't wait for.
            setUpKey()
        } catch (e: CancellationException) {
            throw e
        } catch (e: FileDecryptionException.NoDriveKey) {
            throw e
        } catch (e: Exception) {
            if (!warned) Logger.w(e, TAG) { "Location files go without their Emergency row for now" }
            warned = true
            null
        }
        if (circleKey == null) {
            // Older than the window, no upkeep could share it: kept no longer, however long setup keeps failing.
            owing.withLock {
                owed.keys.removeAll { owed.getValue(it) < now() - WINDOW.inWholeMilliseconds }
                owed[uniqueId] = now()
            }
            return withoutRow
        }
        warned = false
        val globalTransitId = Uuid.random()
        return LocationFileSharing(session.app.slug, globalTransitId, listOf(newFileShareRow(circleKey, fileKey, DRIVE, globalTransitId, CIRCLE, READ)))
    }

    /**
     * The app whose token sends a change to a Location file (a change can't carry shares: the file keeps its rows).
     * Throws as [forNewFile] does, when the drive is private and this device has no key yet.
     */
    suspend fun forChange(): String? {
        if (!session.ready()) return null
        if (waitsForDriveKey()) throw FileDecryptionException.NoDriveKey(DRIVE)
        return session.app.slug
    }

    /** A Location file reached the server: one sent without its row is shared now, if the circle can be set up. */
    fun fileSent(uniqueId: Uuid) {
        scope.launch {
            if (owing.withLock { uniqueId !in owed.keys }) return@launch
            try {
                // No setup here: it's upkeep's, in the foreground, not every upload's.
                val circleKey = setUpKey() ?: return@launch
                val file = location.files.getFileHeaderByUid(DRIVE, uniqueId) ?: return@launch
                shares.share(DRIVE, listOf(shareRow(circleKey, file.keyHeader, DRIVE, file.fileId, CIRCLE, READ)))
                owing.withLock { owed -= uniqueId }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e, TAG) { "Location file $uniqueId not shared with the Emergency circle yet" }
            }
        }
    }

    /** [upkeep] in [scope], its failure logged: [sealOnly] when the circle gains a member, whose files are the circle's already. */
    fun upkeepIn(scope: CoroutineScope, sealOnly: Boolean = false): Job {
        if (sealOnly) return scope.launch { loggedUpkeep(sealOnly = true) }
        while (true) {
            val pending = fullUpkeep.value
            if (pending != null && !pending.isCompleted) return pending
            val job = scope.launch(start = CoroutineStart.LAZY) { loggedUpkeep(sealOnly = false) }
            if (fullUpkeep.compareAndSet(pending, job)) return job.also { it.start() }
            job.cancel()
        }
    }

    private suspend fun loggedUpkeep(sealOnly: Boolean) {
        try {
            upkeep(sealOnly)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(e, TAG) { "Location sharing upkeep failed" }
        }
    }

    /** Adds [odinId] to the Emergency circle, on Location's own sign-in: no other app may give its grants. */
    suspend fun addContact(odinId: OdinId) = signedIn().addToCircle(CIRCLE, odinId)

    suspend fun removeContact(odinId: OdinId) = signedIn().removeFromCircle(CIRCLE, odinId)

    private suspend fun signedIn() = asLocation.takeIf { session.ready() } ?: throw AppNotSignedIn(session.app.slug)

    /**
     * Seals the circle's key to the members whose Location drive is zero knowledge now, and shares the files of the
     * last [WINDOW] that have no row yet. Nothing on a drive that isn't Private Share, or before the Location app signed in.
     */
    suspend fun upkeep(sealOnly: Boolean = false) = upkeeping.withLock {
        // Private with no key on this device yet: the Location screen asks for the sign-in, nothing to log.
        if (!session.ready() || waitsForDriveKey() || location.driveKeys.lockingKey(DRIVE) == null) return@withLock
        val circleKey = setUpCircle() ?: return@withLock
        // A member it can't seal to mustn't keep the files from being shared.
        try {
            sealPending()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, TAG) { "The Emergency circle's key wasn't sealed to its new members" }
        }
        val owes = owing.withLock { owed.isNotEmpty() }
        val token = session.credentials.getActiveCredentials()?.clientAccessToken
        // Once per sign-in, or when something is owed: rows come with each new file otherwise.
        if (owes || (!sealOnly && sharedFor != token)) {
            shareRecent(circleKey)
            sharedFor = token
        }
    }

    /**
     * Opens [owner]'s Location files shared with their Emergency circle, with the circle key they sealed to this
     * identity's own Location drive, whose write-only key comes with the Location app's grant; a file stays unopened
     * (left out) until they have.
     */
    fun fileKeysOf(owner: OdinId) = OwnersFileKeys(owner)

    /** [owner]'s shared files' keys for one read, and how many it couldn't open: their copy of the key hasn't come. */
    inner class OwnersFileKeys(private val owner: OdinId) : ExternalFileKey {
        private val reading = Mutex()
        private var read = false
        private var circleKey: ByteArray? = null

        var unopened = 0
            private set

        // Read once, and only for a file that is shared: an owner whose drive isn't private needs none.
        override suspend fun open(fileId: Uuid, globalTransitId: Uuid?, shares: List<ShareRow>, lockedFileKey: ByteArray): SecureByteArray? {
            // Only a row for the Emergency circle is this reader's; a file it can't open is left out, not the whole read.
            if (shares.isNotEmpty() && shares.none { it.circleId == CIRCLE }) {
                reading.withLock { unopened++ }
                return null
            }
            // A failure to reach anyone fails the read; only a key that's missing or won't open leaves the file out.
            val key = reading.withLock {
                if (!read) {
                    circleKey = ownersKey(owner)
                    read = true
                }
                circleKey
            }
            val opened = key?.let {
                try {
                    SecureByteArray(ShareKeys.openFileKey(it, lockedFileKey, DRIVE, fileId, globalTransitId, CIRCLE))
                } catch (e: ZkOpenException) {
                    Logger.w(e, TAG) { "A file $owner shared with the Emergency circle didn't open" }
                    null
                }
            }
            if (opened == null) reading.withLock { unopened++ }
            return opened
        }
    }

    // An owner's server that refuses the copy (none sealed, or older than the route) leaves the files unopened.
    private suspend fun ownersKey(owner: OdinId): ByteArray? = try {
        val self = session.credentials.getActiveCredentials()?.domain ?: throw AppNotSignedIn(session.app.slug)
        shareKeys.mySealedCircleKey(owner, CIRCLE, self) { location.driveKeys.sealedOpeningKey(DRIVE) }
    } catch (e: OdinApiException) {
        // None sealed (404), or an older server (400); a refusal of this app's own token is a failure, not "not shared".
        if (e.status != 404 && e.status != 400) throw e
        Logger.w(e, TAG) { "$owner's circle key copy not read" }
        null
    } catch (e: ZkOpenException) {
        // Sealed to a drive key this reader no longer has.
        Logger.w(e, TAG) { "$owner's circle key copy didn't open" }
        null
    }

    /** Whether the Location app's own key for its private drive is missing on this device: its points wait for a sign-in. */
    suspend fun waitsForDriveKey(): Boolean {
        if (!session.ready()) return false
        return try {
            if (location.driveKeys.isZeroKnowledgeDrive(DRIVE)) location.driveKeys.lockingKey(DRIVE)
            false
        } catch (e: FileDecryptionException.NoDriveKey) {
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /** At sign-in, from the uploader's reset: the last sign-in's setup goes, unless this one already set up its own. */
    suspend fun forget() = settingUp.withLock {
        val current = session.credentials.getActiveCredentials()?.clientAccessToken
        if (current != null && current == setUpFor) return@withLock
        forgetLocked()
    }

    /** At sign-out: everything the identity's sign-in set up or kept, the stored circle key included. */
    suspend fun forgetAll() = settingUp.withLock {
        forgetLocked()
        store.remove(KEPT_KEY)
        keptKey = null
    }

    private suspend fun forgetLocked() {
        circleKeys.forget()
        setUpFor = null
        sharedFor = null
        owing.withLock { owed.clear() }
        waiting.value = emptyList()
    }

    // The identity's circle key once its circle was set up, here or in an earlier process; never the network.
    private suspend fun setUpKey(): ByteArray? {
        val identity = session.credentials.getActiveCredentials()?.domain?.domainName ?: return null
        val kept = keptKey ?: store.get(KEPT_KEY)?.split('|')?.takeIf { it.size == 2 }?.let { (who, key) -> who to Base64.decode(key) }?.also { keptKey = it }
        return kept?.takeIf { it.first == identity }?.second
    }

    // Once per sign-in, in upkeep: a circle made since (the owner's first password login) is found by the next one.
    private suspend fun setUpCircle(): ByteArray? = settingUp.withLock {
        val signIn = session.credentials.getActiveCredentials() ?: throw AppNotSignedIn(session.app.slug)
        if (setUpFor != signIn.clientAccessToken) {
            // Another sign-in, perhaps another identity's: the circle keys held are the last one's.
            circleKeys.forget()
            if (!timeBoxCircle()) return@withLock null
            setUpFor = signIn.clientAccessToken
        }
        circleKeys.own(CIRCLE).key.also { key ->
            val identity = signIn.domain.domainName
            if (keptKey?.first != identity || !(keptKey!!.second contentEquals key)) {
                store.put(KEPT_KEY, identity + "|" + Base64.encode(key))
                keptKey = identity to key
            }
        }
    }

    // Before anything is shared with it: an older identity's circle still grants plain Read, which the time-boxed read
    // replaces. A brand-new identity has no circle until its owner's first password login: nothing to share with yet.
    private suspend fun timeBoxCircle(): Boolean {
        val circle = connections.getCirclesWithMembers().firstOrNull { Uuid.parse(it.circle.id) == CIRCLE }?.circle ?: return false
        // A grant it can't read in full might be plain Read: nothing is shared until it reads as the time-boxed one.
        if (!circle.grantsReadable) {
            Logger.w(tag = TAG) { "The Emergency circle's grants can't be read in full: nothing is shared with it" }
            return false
        }
        circle.withDriveGrant(locationLabeledDrive.drive, listOf(DrivePermission.ConditionalTemporalRead))?.let {
            Logger.i(tag = TAG) { "The Emergency circle reads the Location drive only through the time-boxed read from now" }
            asLocation.updateCircle(it)
        }
        return true
    }

    // Only to a member's own zero-knowledge Location drive: one its server or others hold the key of would share with them too.
    private suspend fun sealPending() {
        val unsealed = shareKeys.getUnsealedMembers(CIRCLE)
        // A 403 may be this app's own missing permission, and most 400s an unreachable server: neither counted as theirs.
        val keys = peer.memberDriveKeys(
            unsealed, LOCATION_APP.slug, LOCATION_DRIVE_SLUG, lenient = true,
            forbidden = MemberDriveKey.Unknown, otherBadRequest = MemberDriveKey.Unknown,
        )
        circleKeys.seal(CIRCLE, keys.points(), unsealed)
        val notPrivate = keys.filterValues { it == MemberDriveKey.NoDrive || it == MemberDriveKey.Unsupported }.keys.toList()
        waiting.value = notPrivate
        if (notPrivate.isNotEmpty()) Logger.i(tag = TAG) { "Not sealed to ${notPrivate.size} emergency contact(s) whose Location drive isn't private yet" }
    }

    // A share moves a file's modified date, which the time-boxed read goes by: only hours from inside its window, and
    // every device profile, which a reader needs to name the devices.
    private suspend fun shareRecent(circleKey: ByteArray) {
        val since = now() - WINDOW.inWholeMilliseconds
        val hours = FileQueryParams(fileType = listOf(LOCATION_TRACK_FILE_TYPE), userDate = UnixTimeUtcRange(UnixTimeUtc(since), UnixTimeUtc(now() + 1.hours.inWholeMilliseconds)))
        val devices = FileQueryParams(fileType = listOf(LOCATION_DEVICE_FILE_TYPE))
        val found = coroutineScope { listOf(async { files(hours) }, async { files(devices) }).awaitAll().flatten() }
        val unshared = found.filter { file -> file.shares.orEmpty().none { it.circleId == CIRCLE && it.permissions.values.isNotEmpty() } }
        unshared.chunked(DriveShareProvider.MAX_SHARES_PER_REQUEST).forEach { chunk ->
            shares.share(DRIVE, chunk.map { shareRow(circleKey, it.keyHeader, DRIVE, it.fileId, CIRCLE, READ) })
        }
        if (unshared.isNotEmpty()) Logger.i(tag = TAG) { "Shared ${unshared.size} Location file(s) with the Emergency circle" }
        // Only what this pass saw, and what's older than the window it can't share anyway: a file still on its way
        // is shared once it lands.
        val seen = found.mapNotNullTo(HashSet()) { it.fileMetadata.appData.uniqueId }
        owing.withLock { owed.keys.removeAll { it in seen || owed.getValue(it) < since } }
    }

    private suspend fun files(params: FileQueryParams): List<HomebaseFile> {
        val found = mutableListOf<HomebaseFile>()
        // A file the drive key doesn't open (a drive made again) is left out, not the whole pass.
        location.query.forEachPage(DRIVE, params, QueryBatchResultOptionsRequest(maxRecords = PAGE, includeShares = true), skipUnreadable = true) { page ->
            found += page.searchResults.filter { it.serverFileIsEncrypted }
            true
        }
        return found
    }

    // Last, once every property is set: the collector may run on another thread at once.
    init {
        scope.launch { signedInAgain.collect { upkeepIn(scope) } }
    }

    private companion object {
        const val TAG = "LocationEmergencyShares"
        const val KEPT_KEY = "location_emergency_circle_key"
        const val PAGE = 500
        val DRIVE: Uuid = locationLabeledDrive.drive.alias
        val CIRCLE: Uuid = Uuid.parseHex(EMERGENCY_LOCATION_CIRCLE_ID)
        val READ = DrivePermission.Read.value

        // The Location drive's own window for the time-boxed read, as the server sets it today.
        val WINDOW = 7.days
    }
}
