package id.homebase.core.location

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.connections.AppCircleKeys
import id.homebase.api.client.connections.CircleShareKeyProvider
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.connections.MemberDriveKey
import id.homebase.api.client.connections.memberDriveKey
import id.homebase.api.client.connections.withDriveGrant
import id.homebase.api.client.drives.ExternalFileKey
import id.homebase.api.client.drives.FileDecryptionException
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.shares.DriveShareProvider
import id.homebase.api.client.drives.shares.ShareRequest
import id.homebase.api.client.peer.PeerDriveQueryProvider
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.common.time.UnixTimeUtcRange
import id.homebase.api.crypto.ShareKeys
import id.homebase.api.youauth.AppClients
import id.homebase.api.youauth.AppNotSignedIn
import id.homebase.api.youauth.DrivePermission
import id.homebase.core.config.EMERGENCY_LOCATION_CIRCLE_ID
import id.homebase.core.config.LOCATION_APP_SLUG
import id.homebase.core.config.LOCATION_DRIVE_SLUG
import id.homebase.core.config.locationLabeledDrive
import id.homebase.core.ui.screens.location.model.LOCATION_DEVICE_FILE_TYPE
import id.homebase.core.ui.screens.location.model.LOCATION_TRACK_FILE_TYPE
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile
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
    httpClient: HttpClient,
    apps: AppClients,
    // Chat's: the Location app may change its circle but not read it.
    private val connections: ConnectionNetworkProvider,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val location = apps.of(LOCATION_APP_SLUG)
    private val session = location.session
    private val asLocation = ConnectionNetworkProvider(httpClient, session.credentials)
    private val shareKeys = CircleShareKeyProvider(httpClient, session.credentials)
    private val circleKeys = AppCircleKeys(shareKeys) { session.appKey ?: throw AppNotSignedIn(session.clientId) }
    private val shares = DriveShareProvider(httpClient, session.credentials)
    private val peer = PeerDriveQueryProvider(httpClient, session.credentials)

    // An owner's circle key sealed to this identity, opened once per sign-in.
    private val ownersKeys = mutableMapOf<Pair<String, OdinId>, ByteArray>()
    private val opening = Mutex()

    private val settingUp = Mutex()
    // The sign-in the circle was last set up for: once per sign-in, not per file.
    @Volatile private var setUpFor: String? = null

    /** For a new file whose key is [fileKey]; throws when it can't tell, so the file waits rather than goes unshared. */
    suspend fun forNewFile(fileKey: KeyHeader): LocationFileSharing {
        if (!session.ready()) return LocationFileSharing()
        if (!location.driveKeys.isZeroKnowledgeDrive(DRIVE)) return LocationFileSharing(app = session.clientId)
        // Converted since this device signed in: the points wait here for the sign-in that brings the key.
        location.driveKeys.openingKey(DRIVE) ?: throw FileDecryptionException.NoDriveKey(DRIVE)
        val circleKey = setUpCircle() ?: return LocationFileSharing(app = session.clientId)
        val globalTransitId = Uuid.random()
        val locked = ShareKeys.lockFileKeyByGlobalTransitId(circleKey, fileKey.aesKey.toByteArray(), DRIVE, globalTransitId, CIRCLE)
        return LocationFileSharing(session.clientId, globalTransitId, listOf(ShareRequest(Uuid.NIL, CIRCLE, READ, lockedFileKey = locked)))
    }

    /** The app whose token sends a change to a Location file (a change can't carry shares: the file keeps its rows). */
    suspend fun forChange(): String? = if (session.ready()) session.clientId else null

    /**
     * Seals the circle's key to the members whose Location drive is zero knowledge now, and shares the files of the
     * last [WINDOW] that have no row yet. Nothing on a drive that isn't Private Share, or before the Location app signed in.
     */
    suspend fun upkeep() {
        if (!session.ready() || !location.driveKeys.isZeroKnowledgeDrive(DRIVE)) return
        val circleKey = setUpCircle() ?: return
        sealPending()
        shareRecent(circleKey)
    }

    /**
     * Opens [owner]'s Location files shared with their Emergency circle, with the circle key they sealed to this
     * identity's own Location drive; a file stays unopened (left out) until they have.
     */
    fun fileKeysOf(owner: OdinId) = ExternalFileKey { fileId, globalTransitId, _, lockedFileKey ->
        val circleKey = ownersKey(owner) ?: return@ExternalFileKey null
        SecureByteArray(ShareKeys.openFileKey(circleKey, lockedFileKey, DRIVE, fileId, globalTransitId, CIRCLE))
    }

    private suspend fun ownersKey(owner: OdinId): ByteArray? = opening.withLock {
        val signIn = session.credentials.getActiveCredentials() ?: throw AppNotSignedIn(session.clientId)
        ownersKeys[signIn.clientAccessToken to owner]?.let { return@withLock it }
        val sealed = shareKeys.getMySealedKey(owner, CIRCLE) ?: return@withLock null
        // Sealed to this identity's own zero-knowledge Location drive, whose write-only key comes with the Location app's grant.
        val writeOnlyKey = location.driveKeys.sealedOpeningKey(DRIVE) ?: return@withLock null
        ShareKeys.unsealCircleKey(sealed, writeOnlyKey, CIRCLE, signIn.domain).also { ownersKeys[signIn.clientAccessToken to owner] = it }
    }

    // Before anything is shared with it: an older identity's circle still grants plain Read, which the time-boxed read replaces.
    private suspend fun setUpCircle(): ByteArray? = settingUp.withLock {
        val token = session.credentials.getActiveCredentials()?.clientAccessToken ?: throw AppNotSignedIn(session.clientId)
        if (setUpFor != token) {
            // Another sign-in, perhaps another identity's: the circle keys held are the last one's.
            circleKeys.forget()
            // A brand-new identity has no circle until its owner's first password login: nothing to share with yet.
            val circle = connections.getCirclesWithMembers().firstOrNull { Uuid.parse(it.circle.id) == CIRCLE }?.circle ?: return@withLock null
            circle.withDriveGrant(locationLabeledDrive.drive, listOf(DrivePermission.ConditionalTemporalRead))?.let {
                Logger.i(tag = TAG) { "The Emergency circle reads the Location drive only through the time-boxed read from now" }
                asLocation.updateCircle(it)
            }
            setUpFor = token
        }
        circleKeys.own(CIRCLE).key
    }

    private suspend fun sealPending() {
        val unsealed = shareKeys.getUnsealedMembers(CIRCLE)
        if (unsealed.isEmpty()) return
        val points = coroutineScope {
            unsealed.map { member -> async { member to memberPoint(member) } }.awaitAll()
        }.mapNotNull { (member, point) -> point?.let { member to it } }.toMap()
        circleKeys.seal(CIRCLE, points, unsealed)
        (unsealed - points.keys).takeIf { it.isNotEmpty() }?.let { waiting ->
            Logger.i(tag = TAG) { "Not sealed to ${waiting.size} emergency contact(s) whose Location drive isn't zero knowledge yet" }
        }
    }

    // Only a member's own zero-knowledge Location drive: one its server or others hold the key of would share with them too.
    private suspend fun memberPoint(member: OdinId): ByteArray? = try {
        (peer.memberDriveKey(member, LOCATION_APP_SLUG, LOCATION_DRIVE_SLUG) as? MemberDriveKey.Ready)?.point
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(e, TAG) { "$member's Location drive key not read" }
        null
    }

    // A share moves a file's modified date, which the time-boxed read goes by: only files from inside its window.
    private suspend fun shareRecent(circleKey: ByteArray) {
        val since = now() - WINDOW.inWholeMilliseconds
        val hours = FileQueryParams(fileType = listOf(LOCATION_TRACK_FILE_TYPE), userDate = UnixTimeUtcRange(UnixTimeUtc(since), UnixTimeUtc(now() + 1.hours.inWholeMilliseconds)))
        val devices = FileQueryParams(fileType = listOf(LOCATION_DEVICE_FILE_TYPE))
        val unshared = (files(hours) + files(devices)).filter { file -> file.shares.orEmpty().none { it.circleId == CIRCLE && it.permissions.values.isNotEmpty() } }
        if (unshared.isEmpty()) return
        unshared.chunked(DriveShareProvider.MAX_SHARES_PER_REQUEST).forEach { chunk ->
            shares.share(DRIVE, chunk.map { file ->
                val locked = ShareKeys.lockFileKey(circleKey, file.keyHeader.aesKey.toByteArray(), DRIVE, file.fileId, CIRCLE)
                ShareRequest(file.fileId, CIRCLE, READ, lockedFileKey = locked)
            })
        }
        Logger.i(tag = TAG) { "Shared ${unshared.size} Location file(s) with the Emergency circle" }
    }

    private suspend fun files(params: FileQueryParams): List<HomebaseFile> {
        val found = mutableListOf<HomebaseFile>()
        var cursor: String? = null
        do {
            val page = location.query.queryBatch(
                DRIVE,
                QueryBatchRequest(params, QueryBatchResultOptionsRequest(cursorState = cursor, maxRecords = PAGE, includeMetadataHeader = false, includeShares = true)),
            )
            found += page.searchResults.filter { it.serverFileIsEncrypted }
            cursor = page.cursorState
        } while (page.hasMoreRows && cursor != null)
        return found
    }

    private companion object {
        const val TAG = "LocationEmergencyShares"
        const val PAGE = 500
        val DRIVE: Uuid = locationLabeledDrive.drive.alias
        val CIRCLE: Uuid = Uuid.parseHex(EMERGENCY_LOCATION_CIRCLE_ID)
        val READ = DrivePermission.Read.value

        // The Location drive's own window for the time-boxed read, as the server sets it today.
        val WINDOW = 7.days
    }
}
