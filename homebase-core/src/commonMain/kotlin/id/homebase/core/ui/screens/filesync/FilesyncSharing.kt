package id.homebase.core.ui.screens.filesync

import id.homebase.api.client.auth.ApiCredentials
import co.touchlab.kermit.Logger
import id.homebase.api.client.ClientException
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.OdinApiException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.RetryConfig
import id.homebase.api.client.RetryResult
import id.homebase.api.client.ServerException
import id.homebase.api.client.UnauthorizedException
import id.homebase.api.client.connections.RedactedCircleDefinition
import id.homebase.api.client.connections.grantsReadable
import id.homebase.api.client.connections.widenedTo
import id.homebase.api.client.connections.withDrivePermission
import id.homebase.api.client.errorCodeEnum
import id.homebase.api.client.isExistingFileWithUniqueId
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.connections.CircleDesignation
import id.homebase.api.client.connections.CircleShareKeyProvider
import id.homebase.api.client.connections.CircleWithMembers
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.connections.CreateAppCircleRequest
import id.homebase.api.client.connections.DriveGrantRequest
import id.homebase.api.client.connections.EnrollmentOutcomeKind
import id.homebase.api.client.connections.PermissionedDrive
import id.homebase.api.client.connections.SealedMemberShareKey
import id.homebase.api.client.connections.SealedMemberShareKeys
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.ExternalFileKey
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.files.DriveFileHttpProvider
import id.homebase.api.client.drives.files.FileVersionTag
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.shares.DriveShareProvider
import id.homebase.api.client.drives.shares.ShareRequest
import id.homebase.api.client.drives.shares.ShareRow
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.isTransientNetworkFailure
import id.homebase.api.client.peer.PeerDriveQueryProvider
import id.homebase.api.client.withRetryResult
import id.homebase.api.common.OdinId
import id.homebase.api.common.toSecureByteArray
import id.homebase.api.crypto.HashUtil
import id.homebase.api.crypto.ShareKeys
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.serialization.UuidSerializer
import id.homebase.api.util.compareStringUuId
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.DrivePermissionSet
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.core.config.filesyncAppRegistration
import id.homebase.core.config.filesyncLabeledDrive
import id.homebase.core.contacts.PeopleNames
import id.homebase.core.filesync.FilesyncProtocol
import io.ktor.client.HttpClient
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.uuid.Uuid
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** What a person may do with a file shared with them. */
enum class FilesyncAccess(val permissions: List<DrivePermission>) {
    View(listOf(DrivePermission.Read, DrivePermission.React, DrivePermission.Comment)),
    Edit(listOf(DrivePermission.Read, DrivePermission.Write, DrivePermission.React, DrivePermission.Comment)),
}

/** How long a share lasts; [days] null never ends. */
enum class FilesyncExpiry(val days: Int?) {
    Day(1), Week(7), Month(30), Year(365), Never(null);

    fun expiresAt(nowMs: Long): Long? = days?.let { nowMs + it.days.inWholeMilliseconds }

    companion object {
        val Default = Year
    }
}

/** A share made: the circle it went to, and the members whose key waits for them to set up Filesync. */
data class FilesyncShared(val circleId: Uuid, val waiting: List<OdinId>)

/** Whom files are shared with: one person, through a circle of their own, or a named group, a circle of the app's. */
sealed interface FilesyncAudience {
    val members: List<OdinId>

    data class Person(val odinId: OdinId) : FilesyncAudience {
        override val members get() = listOf(odinId)
    }

    data class Group(val circleId: Uuid, val name: String, override val members: List<OdinId>) : FilesyncAudience
}

/** Who this is, whatever its members: a group's members can change while it's shown. */
val FilesyncAudience.id: String
    get() = when (this) {
        is FilesyncAudience.Person -> odinId.domainName
        is FilesyncAudience.Group -> circleId.toString()
    }

internal operator fun PeopleNames.get(audience: FilesyncAudience): String = when (audience) {
    is FilesyncAudience.Person -> get(audience.odinId)
    is FilesyncAudience.Group -> audience.name
}

/** Groups first, then people, each by name. */
internal val PeopleNames.audienceOrder: Comparator<FilesyncAudience>
    get() = compareBy<FilesyncAudience> { it is FilesyncAudience.Person }
        .thenBy { this[it].lowercase() }
        .thenBy { (it as? FilesyncAudience.Person)?.odinId?.domainName }

data class FilesyncShareRecipient(val audience: FilesyncAudience, val access: FilesyncAccess, val expiresAt: Long?)

data class FilesyncSharedFile(val node: FilesyncNode, val handle: FilesyncHandle, val access: FilesyncAccess, val expiresAt: Long?)

/**
 * What a move does to sharing, worked out before it, by the node moved: the people who had it only through the folder
 * it leaves stop seeing it, and it's shared like the folder it enters.
 */
class FilesyncMoveSharing internal constructor(
    internal val stops: Map<Uuid, List<Pair<Uuid, Uuid>>>,
    internal val starts: Map<Uuid, List<ShareRequest>>,
    val losingAccess: List<OdinId>,
) {
    companion object {
        val None = FilesyncMoveSharing(emptyMap(), emptyMap(), emptyList())
    }
}

/**
 * "[odinId] has files for you", left on the recipient's Filesync drive. The desktop daemon reads [sync] (missing is
 * false) only from a marker the drive's owner wrote (senderOdinId null or the owner): while it's true, every computer
 * syncs what [odinId] shares into Homebase/Shared/<odinId>. A marker someone else left never turns sync on.
 */
@Serializable
data class FilesyncMarker(val odinId: String, @Serializable(with = UuidSerializer::class) val driveAlias: Uuid, val sync: Boolean = false)

/** A person who shares files with this identity; [sync]: its computers keep what they share. */
data class FilesyncSharer(val odinId: OdinId, val sync: Boolean)

sealed class FilesyncSharingException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** Sharing writes as Filesync, which this device hasn't signed in to. */
    class NotSignedIn : FilesyncSharingException("Not signed in to Filesync")

    /** [recipients] couldn't be added to the circle shared with. */
    class RecipientNotAdded(val recipients: List<OdinId>) : FilesyncSharingException("$recipients couldn't be added")

    /** [owner] hasn't reviewed this identity's connection, so it won't hand over the keys to what it shared. */
    class NotReviewedByOwner(val owner: OdinId) : FilesyncSharingException("$owner hasn't reviewed this connection")

    /** The group shared with is disabled or no longer a circle of the app's: the server refuses its rows. */
    class GroupGone(val circleId: Uuid) : FilesyncSharingException("group $circleId is disabled or gone")

    /** [owner]'s Filesync hasn't sealed the circle key to this identity yet: it does once this identity has a drive. */
    class NotSealedYet(val owner: OdinId) : FilesyncSharingException("$owner hasn't sealed its key here yet")
}

/**
 * Sharing files with a person (a circle of one, an individual circle) or a group (a circle of the app's): the circle's
 * key, locked with Filesync's app key, locks the file keys of the files shared with it, and each member holds a sealed
 * copy of it. Circles, their keys and shares are Filesync's to write ([FilesyncSession]); everything else goes with the
 * app's own token: the recipient's public key, this identity's own markers, and reading what others share.
 */
class FilesyncSharing(
    httpClient: HttpClient,
    private val appCredentials: CredentialsManager,
    private val connections: ConnectionNetworkProvider,
    private val circleShareKeys: CircleShareKeyProvider,
    private val peer: PeerDriveQueryProvider,
    private val query: DriveQueryProvider,
    private val uploads: DriveUploadProvider,
) {
    private val asFilesync = ConnectionNetworkProvider(httpClient, FilesyncSession.session.credentials)
    private val filesyncKeys = CircleShareKeyProvider(httpClient, FilesyncSession.session.credentials)
    private val filesyncShares = DriveShareProvider(httpClient, FilesyncSession.session.credentials)
    private val filesyncQuery = DriveQueryProvider(httpClient, FilesyncSession.session.credentials)
    private val ownFiles = DriveFileHttpProvider(httpClient, appCredentials)

    private class OwnCircleKey(val locked: ByteArray, val key: ByteArray)

    private val ownKeys = mutableMapOf<Uuid, OwnCircleKey>()
    private val memberKeys = mutableMapOf<Pair<OdinId, Uuid>, ByteArray>()
    private val ownersDriveKeys = mutableMapOf<OdinId, ByteArray>()
    private val keys = Mutex()
    private val editing = Mutex()

    /**
     * After [e]: signs Filesync out when it was a 401 and Filesync's own sign-in is what the server refuses, not the
     * app's or a peer's. Whether it did.
     */
    suspend fun signOutIfRefused(e: Throwable?): Boolean {
        if (e !is UnauthorizedException || !FilesyncSession.session.signedIn) return false
        val probed = FilesyncSession.session.credentials.getActiveCredentials()
        try {
            asFilesync.getCirclesWithMembers()
            return false
        } catch (refused: UnauthorizedException) {
            signOut(probed)
            return true
        } catch (c: CancellationException) {
            throw c
        } catch (other: Exception) {
            return false
        }
    }

    /** Signs this device out of Filesync and drops every circle key that sign-in unlocked: at logout, or once refused. */
    suspend fun signOut(refused: ApiCredentials? = null) {
        FilesyncSession.session.refused(refused ?: FilesyncSession.session.credentials.getActiveCredentials())
        keys.withLock {
            ownKeys.clear()
            memberKeys.clear()
            ownersDriveKeys.clear()
        }
    }

    /**
     * What sharing may offer: whatever the circle every recipient joins grants on the drive, and Write from the editors
     * circle. That circle is widened to Filesync's declaration first, which needs no one's consent.
     */
    suspend fun offeredAccess(): List<FilesyncAccess> {
        // Filesync's own key may update the circle but not read it (ReadCircleMembership).
        val circle = connections.getCirclesWithMembers()
            .firstOrNull { it.circle.slug == FilesyncProtocol.CircleSlug && it.circle.appId == filesyncAppId }?.circle
        // No circle yet: share() makes it at the declaration.
        val granted = (circle?.let { recipientsGrant(it) } ?: declaredGrant()) + DrivePermission.Write
        return FilesyncAccess.entries.filter { granted.containsAll(it.permissions) }
    }

    /**
     * Shares the [files] with [audience]: the circle it went to, and the members without a Filesync drive yet, whose key
     * [sealPending] seals once they have one ([FilesyncShareUpkeep]). Telling its members is the caller's.
     */
    suspend fun share(files: List<FilesyncHandle>, audience: FilesyncAudience, access: FilesyncAccess, expiresAt: Long?): FilesyncShared {
        requireSignedIn()
        val members = audience.members
        val keys = keysOf(members)
        keys.unsupported().takeIf { it.isNotEmpty() }?.let { throw FilesyncSharingException.RecipientNotAdded(it) }
        val points = keys.points()

        // Their individual shares then don't depend on a group they might leave.
        enroll(recipientsCircle(), members)
        val circleId = when (audience) {
            is FilesyncAudience.Group -> audience.circleId
            is FilesyncAudience.Person -> asFilesync.createCircle(
                CreateAppCircleRequest(name = audience.odinId.domainName, slug = individualSlug(audience.odinId), designation = CircleDesignation.Individual)
            ).also { enroll(it, members) }
        }
        sealCircleKey(circleId, points)

        writeRows(files, audience, circleId, access, expiresAt)
        return FilesyncShared(circleId, waiting = members.filter { keys[it] == RecipientKey.NoDrive })
    }

    // One person gets Write from the editors circle; a group from its own circle, which the server requires anyway.
    private suspend fun writeRows(files: List<FilesyncHandle>, audience: FilesyncAudience, circleId: Uuid, access: FilesyncAccess, expiresAt: Long?) {
        val toGroup = audience is FilesyncAudience.Group
        // No rows, no Write for the group.
        if (toGroup && files.isEmpty()) return
        try {
            if (access == FilesyncAccess.Edit) {
                // Locked so syncEditors can't take the Write back before the rows land.
                editing.withLock {
                    when (audience) {
                        is FilesyncAudience.Group -> {
                            // Straight before the update: it rewrites the whole circle.
                            val group = filesyncCircles().firstOrNull { Uuid.parse(it.circle.id) == circleId && !it.circle.disabled }?.circle
                                ?: throw FilesyncSharingException.GroupGone(circleId)
                            if (!group.grantsReadable) Logger.w(tag = TAG) { "group $circleId's grants can't be read: no Write given" }
                            setGroupWrite(group, true)
                        }
                        is FilesyncAudience.Person ->
                            enroll(editorsCircle(), listOf(audience.odinId)).takeIf { it.isNotEmpty() }?.let { throw FilesyncSharingException.RecipientNotAdded(it.toList()) }
                    }
                    putRows(files, circleId, access, expiresAt)
                }
            } else {
                putRows(files, circleId, access, expiresAt)
            }
        } catch (e: Exception) {
            // A failed or cancelled share mustn't leave anyone Write on the whole drive.
            if (access == FilesyncAccess.Edit || toGroup) withContext(NonCancellable) { editorsMayHaveChanged(removalsOnly = true) }
            throw e
        }
        // Sharing as View may have replaced an Edit. Only now may Write go: a row still asking it would be refused.
        if (access != FilesyncAccess.Edit) editorsMayHaveChanged(removalsOnly = true)
    }

    private suspend fun putRows(files: List<FilesyncHandle>, circleId: Uuid, access: FilesyncAccess, expiresAt: Long?) {
        val permissions = DrivePermission.combine(access.permissions)
        files.chunked(DriveShareProvider.MAX_SHARES_PER_REQUEST).forEach { chunk ->
            filesyncShares.share(FilesyncProtocol.DriveAlias, chunk.map { shareRequest(it.fileId, it.keyHeader, circleId, permissions, expiresAt) })
        }
    }

    private suspend fun setGroupWrite(group: RedactedCircleDefinition, granted: Boolean) {
        group.withDrivePermission(filesyncLabeledDrive.drive, DrivePermission.Write, granted)?.let { asFilesync.updateCircle(it) }
    }

    /** Seals each circle's key to the members who have set up Filesync since they were shared with. */
    suspend fun sealPending() {
        requireSignedIn()
        val pending = audienceCircles().keys.chunked(PARALLEL).flatMap { chunk ->
            coroutineScope { chunk.map { async { it to unsealedMembersOrNone(it) } }.awaitAll() }
        }.filter { it.second.isNotEmpty() }
        if (pending.isEmpty()) return
        // One unreachable server leaves only its person waiting.
        val points = keysOf(pending.flatMap { it.second }.distinct(), lenient = true).points()
        pending.forEach { (circleId, unsealed) ->
            try {
                sealCircleKey(circleId, points, unsealed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e, TAG) { "circle $circleId's key not sealed to $unsealed" }
            }
        }
    }

    /**
     * Gives drive Write to exactly the people a live Edit share reaches: one person through the editors circle, a group
     * through its own circle, which grants it while the group has such a share. Write is what lets them change a file,
     * and it also lets them add files anywhere on the drive. Every change here that can end an Edit share runs it;
     * [FilesyncShareUpkeep] runs it for the ones that expire.
     */
    suspend fun syncEditors(removalsOnly: Boolean = false) = editing.withLock {
        requireSignedIn()
        val circles = filesyncCircles()
        val listed = circles.firstOrNull { it.circle.slug == FilesyncProtocol.EditorsCircleSlug }
        // One deposited joins at their next call: counted, so they're neither added again nor left in.
        val current = (listed?.members.orEmpty() + listed?.pendingMembers.orEmpty().map { it.odinId }).toSet()
        val shared = audiencesOf(circles)
        // Disabled groups too: a group keeps Write while its rows ask it, enabled or not, and has it back when enabled.
        val (readable, unreadable) = circles.filter { it.circle.isGroup() }.partition { it.circle.grantsReadable }
        if (unreadable.isNotEmpty()) Logger.w(tag = TAG) { "groups ${unreadable.map { it.circle.id }}: grants can't be read, their Write is left as it is" }
        val groups = readable.associate { Uuid.parse(it.circle.id) to it.circle }
        val writing = groups.filterValues { it.withDrivePermission(filesyncLabeledDrive.drive, DrivePermission.Write, granted = false) != null }.keys
        // When an Edit share can only have ended, there's nothing to read unless Write could be taken from someone.
        if (removalsOnly && current.isEmpty() && writing.isEmpty()) return@withLock
        // A person's own circle decides whether they're an editor; a group's decides only its own Write.
        val people = shared.entries.mapNotNull { (id, a) -> (a as? FilesyncAudience.Person)?.let { id to it.odinId } }.toMap()
            .let { all -> if (removalsOnly) all.filterValues { it in current } else all }
        val givable = if (removalsOnly) emptySet() else groups.keys.filterTo(HashSet()) { it in shared }
        val scanned = people.keys + writing + givable
        val editingCircles = HashSet<Uuid>()
        val confirmed = HashSet<OdinId>()
        if (scanned.isNotEmpty()) {
            filesyncQuery.forEachFilesyncPage(
                FileQueryParams(fileType = listOf(FilesyncProtocol.FolderFileType, FilesyncProtocol.FileFileType), sharedWith = scanned.toList()),
                QueryBatchResultOptionsRequest(maxRecords = PAGE, includeShares = true),
            ) { page ->
                // includeShares returns only live rows.
                page.searchResults.forEach { file ->
                    file.shares.orEmpty().filter { it.circleId in scanned && it.access() == FilesyncAccess.Edit }.forEach { row ->
                        if (editingCircles.add(row.circleId)) people[row.circleId]?.let { confirmed += it }
                    }
                }
                if (removalsOnly) !confirmed.containsAll(current) || !editingCircles.containsAll(writing) else editingCircles.size < scanned.size
            }
        }
        // Each part is tried: a refused editor mustn't leave a group its Write, nor one group the next.
        var failed: Exception? = null
        suspend fun trying(what: () -> String, change: suspend () -> Unit) = try {
            change()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Without its trace: the first failure is thrown at the end, and logged there.
            Logger.w(tag = TAG) { "${what()}: ${e.message}" }
            failed = failed ?: e
        }
        val add = if (removalsOnly) emptySet() else confirmed - current
        val remove = current - confirmed
        if (add.isNotEmpty() || remove.isNotEmpty()) trying({ "editors not brought up to date" }) {
            val circleId = listed?.circle?.id?.let(Uuid::parse) ?: editorsCircle()
            enroll(circleId, add)
            remove.forEach { asFilesync.removeFromCircle(circleId, it) }
        }
        val take = writing - editingCircles
        val give = editingCircles.filter { it in givable && it !in writing }
        if (take.isNotEmpty() || give.isNotEmpty()) {
            // Read again: the update rewrites the whole circle, and the scan may have been long.
            val now = filesyncCircles().associate { Uuid.parse(it.circle.id) to it.circle }
            for (id in take + give) trying({ "group $id's Write not ${if (id in give) "given" else "taken"}" }) {
                now[id]?.let { setGroupWrite(it, granted = id in give) }
            }
        }
        failed?.let { throw it }
    }

    /**
     * Makes a group called [name] of [members]: a circle of the app's granting the drive what the circle every recipient
     * joins grants. It grants Write as well only while it has an Edit share ([writeRows]).
     */
    suspend fun createGroup(name: String, members: List<OdinId>): FilesyncAudience.Group {
        requireSignedIn()
        val circleId = asFilesync.createCircle(CreateAppCircleRequest(name = name, slug = groupSlug(), driveGrants = recipientsDriveGrants()))
        val refused = enroll(circleId, members)
        if (refused.isNotEmpty()) {
            asFilesync.deleteCircle(circleId, removeMembers = true)
            throw FilesyncSharingException.RecipientNotAdded(refused.toList())
        }
        return FilesyncAudience.Group(circleId, name, members.sortedBy { it.domainName })
    }

    /**
     * Makes [group]'s members [members]: whoever's added sees everything shared with it, whoever's removed stops seeing
     * it. Those who couldn't be added are named once the rest is done; the ones added are returned, for telling.
     */
    suspend fun setGroupMembers(group: FilesyncAudience.Group, members: List<OdinId>): List<OdinId> {
        requireSignedIn()
        val keys = keysOf(members.filter { it !in group.members })
        val added = keys.keys.filter { it !in keys.unsupported() }
        if (added.isNotEmpty()) enroll(recipientsCircle(), added)
        val refused = enroll(group.circleId, added) + keys.unsupported()
        val joined = added.filter { it !in refused }
        sealCircleKey(group.circleId, keys.points().filterKeys { it in joined })
        group.members.filter { it !in members }.forEach { asFilesync.removeFromCircle(group.circleId, it) }

        if (refused.isNotEmpty()) throw FilesyncSharingException.RecipientNotAdded(refused.toList())
        return joined
    }

    /** Who [fileId] is shared with now, withdrawn and expired shares left out. */
    suspend fun sharedWith(fileId: Uuid): List<FilesyncShareRecipient> {
        requireSignedIn()
        val (audiences, rows) = coroutineScope {
            val audiences = async { audienceCircles() }
            val rows = async { filesyncShares.shares(FilesyncProtocol.DriveAlias, fileId) }
            audiences.await() to rows.await()
        }
        val now = Clock.System.now().toEpochMilliseconds()
        return rows.mapNotNull { row ->
            val audience = audiences[row.circleId] ?: return@mapNotNull null
            // Expired rows are listed too, for renewing; they no longer share anything.
            if (row.expiresAt?.let { it <= now } == true) return@mapNotNull null
            row.access()?.let { FilesyncShareRecipient(audience, it, row.expiresAt) }
        }
    }

    /** Shares [file] with [audience] again on new terms; the new row replaces the old. */
    suspend fun renew(file: FilesyncHandle, audience: FilesyncAudience, access: FilesyncAccess, expiresAt: Long?) {
        requireSignedIn()
        val circleId = circleOf(audience) ?: error("no circle for $audience")
        // A group's circle may have lost Write since the row was written.
        if (audience is FilesyncAudience.Group) writeRows(listOf(file), audience, circleId, access, expiresAt)
        else putRows(listOf(file), circleId, access, expiresAt)
    }

    /** Stops sharing [tree] (node id to handle, a folder's contents included) with [audience] wherever it is; the nodes it stopped. */
    suspend fun withdraw(tree: Map<Uuid, FilesyncHandle>, audience: FilesyncAudience): Set<Uuid> {
        requireSignedIn()
        val circleId = circleOf(audience) ?: return emptySet()
        val rows = liveShares(tree.keys)
        val shared = tree.filterKeys { id -> rows[id].orEmpty().any { it.circleId == circleId } }
        withdrawAll(shared.values.map { it.fileId to circleId })
        if (shared.isNotEmpty()) editorsMayHaveChanged(removalsOnly = true)
        return shared.keys
    }

    /** Shares a new node like the folder it was made in: the same people, access and end; whether there was any to share. */
    suspend fun inherit(parentId: Uuid, nodeId: Uuid, keyHeader: KeyHeader): Boolean {
        if (parentId == FilesyncProtocol.RootNodeId) return false
        if (!FilesyncSession.session.ready()) return false
        val result = withRetryResult(RETRY, TAG) {
            val found = filesyncQuery.queryBatch(
                FilesyncProtocol.DriveAlias,
                QueryBatchRequest(
                    queryParams = FileQueryParams(clientUniqueIdAtLeastOne = listOf(parentId, nodeId)),
                    resultOptionsRequest = QueryBatchResultOptionsRequest(maxRecords = 2, includeShares = true),
                ),
            ).searchResults.associateBy { it.fileMetadata.appData.uniqueId }
            // includeShares returns only live rows.
            val rows = found[parentId]?.shares.orEmpty().takeIf { it.isNotEmpty() } ?: return@withRetryResult false
            val fileId = found[nodeId]?.fileId ?: error("node $nodeId isn't on the drive")
            filesyncShares.share(FilesyncProtocol.DriveAlias, rows.map { shareRequest(fileId, keyHeader, it) })
            true
        }
        signOutIfRefused((result as? RetryResult.Failure)?.exception)
        return result.getOrThrow() == true
    }

    /**
     * How moving [nodes] into [into] changes their sharing, and that of everything below them as [tree] lists it (by
     * node id, the node's own handle included). A share is taken to come from the folder a node leaves when that folder
     * is shared with the same person.
     */
    suspend fun planMove(nodes: List<FilesyncNode>, into: Uuid, tree: suspend (FilesyncNode) -> Map<Uuid, FilesyncHandle>): FilesyncMoveSharing {
        if (!FilesyncSession.session.signedIn) return FilesyncMoveSharing.None
        val folders = liveShares(nodes.mapTo(HashSet()) { it.parentId } + into)
        // Neither folder shares anything: the move changes no one's access, and big folders aren't walked for it.
        if (folders.isEmpty()) return FilesyncMoveSharing.None
        val audiences = audienceCircles()
        val entering = folders[into].orEmpty()
        val kept = entering.mapTo(HashSet()) { it.circleId }
        val trees = nodes.associate { it.nodeId to tree(it) }
        val rows = liveShares(trees.values.flatMapTo(HashSet()) { it.keys })
        val stops = mutableMapOf<Uuid, List<Pair<Uuid, Uuid>>>()
        val starts = mutableMapOf<Uuid, List<ShareRequest>>()
        for (node in nodes) {
            val tree = trees.getValue(node.nodeId)
            val leaving = folders[node.parentId].orEmpty().map { it.circleId }.filter { it !in kept && it in audiences }.toSet()
            stops[node.nodeId] = tree.flatMap { (id, handle) -> rows[id].orEmpty().filter { it.circleId in leaving }.map { handle.fileId to it.circleId } }
            starts[node.nodeId] = tree.flatMap { (id, handle) ->
                val has = rows[id].orEmpty().mapTo(HashSet()) { it.circleId }
                entering.filter { it.circleId !in has }.map { shareRequest(handle.fileId, handle.keyHeader, it) }
            }
        }
        val losing = stops.values.flatten().mapNotNull { audiences[it.second] }.flatMap { it.members }.distinct().sortedBy { it.domainName }
        return FilesyncMoveSharing(stops, starts, losing)
    }

    /** Carries out [plan] for the nodes that did move. */
    suspend fun applyMove(plan: FilesyncMoveSharing, moved: Collection<Uuid>) {
        moved.flatMap { plan.starts[it].orEmpty() }.chunked(DriveShareProvider.MAX_SHARES_PER_REQUEST).forEach { chunk ->
            withRetryResult(RETRY, TAG) { filesyncShares.share(FilesyncProtocol.DriveAlias, chunk) }.getOrThrow()
        }
        withdrawAll(moved.flatMap { plan.stops[it].orEmpty() })
        if (moved.any { !plan.starts[it].isNullOrEmpty() || !plan.stops[it].isNullOrEmpty() }) editorsMayHaveChanged(removalsOnly = true)
    }

    // One DELETE per row, a few at a time.
    private suspend fun withdrawAll(rows: List<Pair<Uuid, Uuid>>) = rows.chunked(PARALLEL).forEach { chunk ->
        coroutineScope {
            chunk.map { (fileId, circleId) ->
                async { withRetryResult(RETRY, TAG) { filesyncShares.withdraw(FilesyncProtocol.DriveAlias, fileId, circleId) }.getOrThrow() }
            }.awaitAll()
        }
    }

    // The change itself is done; a failure here is caught up by the next upkeep.
    private suspend fun editorsMayHaveChanged(removalsOnly: Boolean = false) {
        try {
            syncEditors(removalsOnly)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, TAG) { "Write on the drive not brought up to date" }
        }
    }

    /** The live shares of each of [nodeIds] that has any. */
    private suspend fun liveShares(nodeIds: Set<Uuid>): Map<Uuid, List<ShareRow>> =
        nodeIds.chunked(PAGE).flatMap { chunk ->
            filesyncQuery.queryBatch(
                FilesyncProtocol.DriveAlias,
                QueryBatchRequest(
                    queryParams = FileQueryParams(clientUniqueIdAtLeastOne = chunk),
                    resultOptionsRequest = QueryBatchResultOptionsRequest(maxRecords = chunk.size, includeShares = true),
                ),
            ).searchResults.mapNotNull { file ->
                val nodeId = file.fileMetadata.appData.uniqueId ?: return@mapNotNull null
                file.shares?.takeIf { it.isNotEmpty() }?.let { nodeId to it }
            }
        }.toMap()

    /** The nodes in [folderId] with a live share. */
    suspend fun sharedIn(folderId: Uuid): Set<Uuid> {
        requireSignedIn()
        val shared = HashSet<Uuid>()
        filesyncQuery.forEachFilesyncPage(
            FileQueryParams(fileType = listOf(FilesyncProtocol.FolderFileType, FilesyncProtocol.FileFileType), groupId = listOf(folderId)),
            QueryBatchResultOptionsRequest(maxRecords = PAGE, includeShares = true),
        ) { page ->
            page.searchResults.forEach { file -> if (!file.shares.isNullOrEmpty()) file.fileMetadata.appData.uniqueId?.let(shared::add) }
            true
        }
        return shared
    }

    /** The groups this identity made, by name, then the people it has shared files with. */
    suspend fun audiences(): List<FilesyncAudience> {
        requireSignedIn()
        return audienceCircles().values.sortedWith(
            // People sort where they're shown, by name; that order isn't known here.
            compareBy<FilesyncAudience> { it is FilesyncAudience.Person }.thenBy { (it as? FilesyncAudience.Group)?.name?.lowercase() }
        )
    }

    /** Those of the [audiences] something is shared with now, Recently deleted counted: restored, its file is shared again. */
    suspend fun sharedWithNow(): List<FilesyncAudience> {
        requireSignedIn()
        val sharing = audienceCircles().entries.chunked(PARALLEL).flatMap { chunk ->
            coroutineScope { chunk.map { (id, audience) -> async { audience.takeIf { sharesAnything(id) } } }.awaitAll() }
        }
        return sharing.filterNotNull()
    }

    /**
     * Ends everything shared with [audience], what's in Recently deleted too. Its circle stays: a member's computer
     * hears that a share ended only while a row and a circle still name them.
     */
    suspend fun stopSharingWith(audience: FilesyncAudience) {
        requireSignedIn()
        val circleId = circleOf(audience) ?: error("no circle of $audience")
        var failed: Exception? = null
        try {
            // Read again after each pass: a share written meanwhile would outlive a single one.
            repeat(STOP_PASSES + 1) { pass ->
                val shared = withRetryResult(RETRY, TAG) {
                    buildList {
                        filesyncQuery.forEachFilesyncPage(nodesSharedWith(circleId, liveOnly = false), BY_CREATION.copy(maxRecords = PAGE)) { page ->
                            addAll(page.searchResults.map { it.fileId })
                            true
                        }
                    }
                }.getOrThrow().orEmpty()
                if (shared.isEmpty()) return
                if (pass == STOP_PASSES) throw failed ?: IllegalStateException("shares with $circleId keep being written")
                failed = withdrawEach(shared, circleId) ?: failed
            }
        } finally {
            // However it ended, nobody keeps Write on the drive for Edit shares that are gone.
            withContext(NonCancellable) { editorsMayHaveChanged(removalsOnly = true) }
        }
    }

    // A row refused, its file deleted for good meanwhile, is passed over; with the server out of reach, each few after would wait as long to fail.
    private suspend fun withdrawEach(fileIds: List<Uuid>, circleId: Uuid): Exception? {
        var failed: Exception? = null
        fileIds.chunked(PARALLEL).forEach { chunk ->
            val failures = coroutineScope {
                chunk.map { fileId ->
                    async { (withRetryResult(RETRY, TAG) { filesyncShares.withdraw(FilesyncProtocol.DriveAlias, fileId, circleId) } as? RetryResult.Failure)?.exception }
                }.awaitAll()
            }.filterNotNull()
            if (failures.size == chunk.size && failures.all { UNREACHED(it) || it is UnauthorizedException }) throw failures.first()
            failed = failed ?: failures.firstOrNull()
        }
        return failed
    }

    // Yes when it can't be read: one audience's failed answer mustn't hide the others. A refused sign-in is passed on.
    private suspend fun sharesAnything(circleId: Uuid): Boolean {
        val asked = withRetryResult(RETRY, TAG) {
            filesyncQuery.queryBatch(
                FilesyncProtocol.DriveAlias,
                QueryBatchRequest(nodesSharedWith(circleId, liveOnly = false), BY_CREATION.copy(maxRecords = 1)),
            ).searchResults.isNotEmpty()
        }
        if (asked !is RetryResult.Failure) return asked.getOrNull() == true
        if (asked.exception is UnauthorizedException) throw asked.exception
        Logger.w(asked.exception, TAG) { "whether anything is shared with $circleId couldn't be read" }
        return true
    }

    private fun nodesSharedWith(circleId: Uuid, liveOnly: Boolean) = FileQueryParams(
        fileType = listOf(FilesyncProtocol.FolderFileType, FilesyncProtocol.FileFileType),
        fileState = listOf(FileState.Active),
        sharedWith = listOf(circleId),
        archivalStatus = FilesyncStatus.Live.archivalStatus.takeIf { liveOnly },
    )

    /** Whom [circleId] shares with, when it's one of this identity's. */
    suspend fun audienceOf(circleId: Uuid): FilesyncAudience? {
        requireSignedIn()
        return audienceCircles()[circleId]
    }

    /** The files shared with [audience] now, each with the access its share gives. */
    suspend fun sharedWithAudience(audience: FilesyncAudience): List<FilesyncSharedFile> {
        requireSignedIn()
        val circleId = circleOf(audience) ?: return emptyList()
        val found = mutableListOf<FilesyncSharedFile>()
        filesyncQuery.forEachFilesyncPage(
            nodesSharedWith(circleId, liveOnly = true),
            QueryBatchResultOptionsRequest(maxRecords = PAGE, includeMetadataHeader = true, includeShares = true),
        ) { page ->
            page.searchResults.forEach { file ->
                val row = file.shares.orEmpty().firstOrNull { it.circleId == circleId } ?: return@forEach
                val access = row.access() ?: return@forEach
                file.toFilesyncNode()?.let { (node, handle) -> found += FilesyncSharedFile(node, handle, access, row.expiresAt) }
            }
            true
        }
        return found
    }

    /** The people this identity keeps a marker for, newest first; synced when a marker of its own says so. */
    suspend fun sharers(): List<FilesyncSharer> =
        markerFiles().filter { it.trusted }.groupBy { it.sharer }
            .map { (sharer, files) -> FilesyncSharer(sharer, files.any { it.own && it.marker.sync }) }

    /**
     * [own]: this identity wrote it, the only kind whose [FilesyncMarker.sync] counts. [trusted]: it lists its sharer,
     * as one someone else left (an older client's, or an editor's) does when it names its sender. [content] as stored,
     * keys this version doesn't know too, so a change of sync keeps them.
     */
    private class MarkerFile(val sharer: OdinId, val marker: FilesyncMarker, val content: JsonObject, val own: Boolean, val trusted: Boolean, val file: HomebaseFile)

    private suspend fun markerFiles(params: FileQueryParams = FileQueryParams(fileType = listOf(FilesyncProtocol.MarkerFileType))): List<MarkerFile> {
        val self = appCredentials.getActiveCredentials()?.domain
        return query.queryBatch(
            FilesyncProtocol.DriveAlias,
            QueryBatchRequest(
                queryParams = params,
                resultOptionsRequest = QueryBatchResultOptionsRequest(
                    maxRecords = PAGE,
                    includeMetadataHeader = true,
                    ordering = QueryBatchSortOrder.NewestFirst,
                    // Not any change: changing whether a sharer syncs mustn't move them up the list.
                    sorting = QueryBatchSortField.CreatedDate,
                ),
            ),
        ).searchResults.filter { it.fileState == FileState.Active }.mapNotNull { file ->
            val content = file.fileMetadata.appData.content
                ?.let { runCatching { OdinSystemSerializer.json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return@mapNotNull null
            val marker = runCatching { OdinSystemSerializer.json.decodeFromJsonElement(FilesyncMarker.serializer(), content) }.getOrNull() ?: return@mapNotNull null
            val sender = file.fileMetadata.senderOdinId
            val named = runCatching { OdinId(marker.odinId) }.getOrNull() ?: return@mapNotNull null
            val own = sender == null || sender == self
            MarkerFile(named, marker, content, own, trusted = own || sender.domainName.equals(marker.odinId, ignoreCase = true), file)
        }
    }

    private fun whyUnopened(owner: OdinId, failures: Collection<Exception>): Exception =
        failures.firstNotNullOfOrNull { e ->
            (e as? ForbiddenException)?.takeIf { it.problem?.errorCodeEnum() == OdinClientErrorCode.NotReviewedByOwner }
                ?.let { FilesyncSharingException.NotReviewedByOwner(owner) }
        } ?: failures.firstOrNull { it is FilesyncSharingException.NotSealedYet } ?: failures.first()

    /** Keeps [sharer] among [sharers], so their files can be found again without the chat message that told of them. */
    suspend fun keepSharer(sharer: OdinId) {
        if (markerFiles().any { it.trusted && it.sharer == sharer }) return
        addMarker(sharer, sync = false)
    }

    /**
     * Whether this identity's computers sync what [sharer] shares, in its own marker for them: changed in place, never
     * deleted. One [sharer] left in its place keeps its sender through any update, so turning sync on replaces it.
     */
    suspend fun setSync(sharer: OdinId, sync: Boolean) {
        val self = requireNotNull(appCredentials.getActiveCredentials()).domain
        val params = FileQueryParams(fileType = listOf(FilesyncProtocol.MarkerFileType), clientUniqueIdAtLeastOne = listOf(markerId(sharer, self)))
        repeat(MARKER_ATTEMPTS) {
            val held = markerFiles(params).firstOrNull()
            val done = when {
                held == null -> addMarker(sharer, sync)
                held.own -> held.marker.sync == sync || updateMarker(held, sync)
                !sync -> true
                else -> {
                    dropForeignMarker(held)
                    false
                }
            }
            if (done) return
        }
        error("couldn't write $sharer's marker")
    }

    // A soft delete's tombstone gives up the uniqueId, so this identity's own marker can take it on the next pass.
    private suspend fun dropForeignMarker(held: MarkerFile) {
        val versionTag = checkNotNull(held.file.fileMetadata.versionTag) { "${held.sharer}'s marker has no versionTag" }
        val refused = ownFiles.softDeleteFiles(FilesyncProtocol.DriveAlias, listOf(FileVersionTag(held.file.fileId, versionTag))).results
            .mapNotNull { it.errorCode } - setOf(OdinClientErrorCode.VersionTagMismatch, OdinClientErrorCode.FileNotFound)
        check(refused.isEmpty()) { "${held.sharer}'s marker wasn't deleted: $refused" }
    }

    /** False when another device added it first. */
    private suspend fun addMarker(sharer: OdinId, sync: Boolean): Boolean {
        val self = requireNotNull(appCredentials.getActiveCredentials()).domain
        val keyHeader = KeyHeader.newRandom16()
        val marker = FilesyncMarker(sharer.domainName, FilesyncProtocol.DriveAlias, sync)
        val metadata = markerMetadata(markerId(sharer, self), Clock.System.now().toEpochMilliseconds(), OdinSystemSerializer.serialize(marker)).encryptContent(keyHeader)
        return try {
            uploads.uploadFile(UploadFileRequest(driveId = FilesyncProtocol.DriveAlias, keyHeader = keyHeader, metadata = metadata))
            true
        } catch (e: ClientException) {
            if (!e.isExistingFileWithUniqueId()) throw e
            false
        }
    }

    /** False when another device changed or removed it since it was read. */
    private suspend fun updateMarker(file: MarkerFile, sync: Boolean): Boolean {
        val keyHeader = file.file.keyHeader.withNewIv()
        val appData = file.file.fileMetadata.appData
        val content = JsonObject(file.content + (SYNC_KEY to JsonPrimitive(sync))).toString()
        val metadata = markerMetadata(appData.uniqueId, appData.userDate, content, file.file.fileMetadata.versionTag)
        return uploads.updateUnlessChangedElsewhere(filesyncUpdate(file.file.fileId, keyHeader, metadata.encryptContent(keyHeader)))
    }

    private fun markerMetadata(uniqueId: Uuid?, userDate: Long?, content: String, versionTag: Uuid? = null) = UploadFileMetadata(
        allowDistribution = false,
        isEncrypted = true,
        accessControlList = AccessControlList(requiredSecurityGroup = SecurityGroupType.Owner.value),
        appData = UploadAppFileMetaData(
            uniqueId = uniqueId,
            fileType = FilesyncProtocol.MarkerFileType,
            dataType = 0,
            userDate = userDate,
            content = content,
        ),
        versionTag = versionTag,
    )

    /** The files and folders [owner] shares with this identity, opened with the keys their shares unlock. */
    suspend fun sharedBy(owner: OdinId): List<Pair<FilesyncNode, FilesyncHandle>> =
        sharedBy(owner, FileQueryParams(fileType = listOf(FilesyncProtocol.FolderFileType, FilesyncProtocol.FileFileType), archivalStatus = FilesyncStatus.Live.archivalStatus))

    /** [owner]'s files with these global transit ids that this identity can open now. */
    internal suspend fun sharedByGlobalTransitId(owner: OdinId, globalTransitIds: List<Uuid>): List<Pair<FilesyncNode, FilesyncHandle>> =
        sharedBy(owner, FileQueryParams(globalTransitId = globalTransitIds))

    /**
     * One locked key per circle [folder] is shared with this identity through: a file added to it is shared as the folder
     * is with them. Bound to [globalTransitId], which the file doesn't have yet; circles this identity isn't in get
     * theirs from the owner's device.
     */
    internal suspend fun sharesOfNewFileIn(owner: OdinId, folder: FilesyncHandle, fileKey: KeyHeader, globalTransitId: Uuid): List<ShareRequest> {
        val self = requireNotNull(appCredentials.getActiveCredentials()).domain
        return folder.shares.filter { it.permissions.values.isNotEmpty() }.map { row ->
            val circleKey = memberCircleKey(owner, row.circleId, self)
            val locked = ShareKeys.lockFileKeyByGlobalTransitId(circleKey, fileKey.aesKey.toByteArray(), FilesyncProtocol.DriveAlias, globalTransitId, row.circleId)
            ShareRequest(Uuid.NIL, row.circleId, DrivePermission.combine(row.permissions.values), expiresAt = row.expiresAt, lockedFileKey = locked)
        }
    }

    /** [owner]'s Filesync drive's write-only key: what this identity adds there is sealed to it. */
    internal suspend fun ownersDriveKey(owner: OdinId): ByteArray = keys.withLock {
        ownersDriveKeys.getOrPut(owner) { ShareKeys.pointOfJwk(peer.drivePublicKey(owner, FilesyncProtocol.AppSlug, FilesyncProtocol.DriveSlug).publicKeyJwk) }
    }

    private suspend fun sharedBy(owner: OdinId, params: FileQueryParams): List<Pair<FilesyncNode, FilesyncHandle>> {
        val self = requireNotNull(appCredentials.getActiveCredentials()).domain
        // A circle whose key won't open leaves its files out of the page; why is kept here, asked once per circle.
        val refused = HashMap<Uuid, Exception>()
        val byShare = ExternalFileKey { fileId, globalTransitId, shares, locked ->
            val circleId = shares.firstOrNull()?.circleId ?: error("file $fileId came with no share")
            if (circleId in refused) return@ExternalFileKey null
            val circleKey = try {
                memberCircleKey(owner, circleId, self)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(e, TAG) { "$owner's circle $circleId won't open here" }
                refused[circleId] = e
                return@ExternalFileKey null
            }
            ShareKeys.openFileKey(circleKey, locked, FilesyncProtocol.DriveAlias, fileId, globalTransitId, circleId).toSecureByteArray()
        }
        val found = mutableListOf<Pair<FilesyncNode, FilesyncHandle>>()
        query.forEachFilesyncPage(
            params,
            QueryBatchResultOptionsRequest(maxRecords = PAGE, includeMetadataHeader = true),
            ownerOdinId = owner,
            externalFileKey = byShare,
        ) { page ->
            found += page.searchResults.filter { it.fileState == FileState.Active }.mapNotNull { it.toFilesyncNode(addedByOtherThan = owner) }
            true
        }
        // Nothing opened: say why rather than show an empty share.
        if (found.isEmpty() && refused.isNotEmpty()) throw whyUnopened(owner, refused.values)
        return found
    }

    /** Adds [members] to [circleId]; the ones it refused. One deposited joins at their next call, and a later share seals to them. */
    private suspend fun enroll(circleId: Uuid, members: Collection<OdinId>): Set<OdinId> =
        members.chunked(ADD_MANY_LIMIT).flatMapTo(HashSet()) { chunk ->
            asFilesync.addManyToCircle(circleId.toString(), chunk.map(OdinId::domainName)).outcomes
                .filter { it.kind != EnrollmentOutcomeKind.Enrolled && it.kind != EnrollmentOutcomeKind.Deposited }.map { it.odinId }
        }

    private suspend fun shareRequest(fileId: Uuid, keyHeader: KeyHeader, circleId: Uuid, permissions: Int, expiresAt: Long?): ShareRequest {
        val locked = ShareKeys.lockFileKey(ownCircleKey(circleId).key, keyHeader.aesKey.toByteArray(), FilesyncProtocol.DriveAlias, fileId, circleId)
        return ShareRequest(fileId, circleId, permissions, expiresAt = expiresAt, lockedFileKey = locked)
    }

    /** A share like [row], of another file. */
    private suspend fun shareRequest(fileId: Uuid, keyHeader: KeyHeader, row: ShareRow): ShareRequest =
        shareRequest(fileId, keyHeader, row.circleId, DrivePermission.combine(row.permissions.values), row.expiresAt)

    private suspend fun sealCircleKey(circleId: Uuid, points: Map<OdinId, ByteArray>, unsealedMembers: List<OdinId>? = null) {
        val unsealed = (unsealedMembers ?: filesyncKeys.getUnsealedMembers(circleId)).filter { it in points }
        if (unsealed.isEmpty()) return
        val own = ownCircleKey(circleId)
        val sealed = unsealed.map { SealedMemberShareKey(it.domainName, ShareKeys.sealCircleKey(own.key, points.getValue(it), circleId, it)) }
        filesyncKeys.setMemberKeys(circleId, SealedMemberShareKeys(own.locked, sealed))
    }

    /** The point to seal to of each of [recipients] who has a Filesync drive, each from their own server, a few at a time. */
    private sealed interface RecipientKey {
        class Ready(val point: ByteArray) : RecipientKey

        /** No Filesync drive yet: sealed to once there is. */
        data object NoDrive : RecipientKey

        /** A drive whose key others hold too: never sealed to. */
        data object Unsupported : RecipientKey
    }

    private fun Map<OdinId, RecipientKey>.points(): Map<OdinId, ByteArray> =
        mapNotNull { (id, key) -> (key as? RecipientKey.Ready)?.let { id to it.point } }.toMap()

    private fun Map<OdinId, RecipientKey>.unsupported(): List<OdinId> = filterValues { it == RecipientKey.Unsupported }.keys.toList()

    /** Each of [recipients]' drive key, from their own server, a few at a time; [lenient] takes an unreachable one as no drive yet. */
    private suspend fun keysOf(recipients: List<OdinId>, lenient: Boolean = false): Map<OdinId, RecipientKey> =
        recipients.chunked(PARALLEL).flatMap { chunk ->
            coroutineScope {
                chunk.map { recipient ->
                    async {
                        recipient to try {
                            recipientKey(recipient)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (!lenient) throw e
                            Logger.w(e, TAG) { "$recipient's drive key not read" }
                            RecipientKey.NoDrive
                        }
                    }
                }.awaitAll()
            }
        }.toMap()

    private suspend fun recipientKey(recipient: OdinId): RecipientKey {
        val key = try {
            peer.drivePublicKey(recipient, FilesyncProtocol.AppSlug, FilesyncProtocol.DriveSlug)
        } catch (e: OdinApiException) {
            // No Filesync drive there (404; 400 or 403 from an older server): sharing is off.
            if (e !is NotFoundException && e !is ClientException && e !is ForbiddenException) throw e
            return RecipientKey.NoDrive
        }
        // Its server and members hold a collaborative drive's key: sealing to it would share with them too.
        if (!key.isZeroKnowledge || key.sharingModel == "collaborative") return RecipientKey.Unsupported
        return RecipientKey.Ready(ShareKeys.pointOfJwk(key.publicKeyJwk))
    }

    private suspend fun unsealedMembersOrNone(circleId: Uuid): List<OdinId> =
        try {
            filesyncKeys.getUnsealedMembers(circleId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, TAG) { "circle $circleId's unsealed members not read" }
            emptyList()
        }

    private suspend fun ownCircleKey(circleId: Uuid): OwnCircleKey = keys.withLock {
        ownKeys[circleId]?.let { return@withLock it }
        val appKey = FilesyncSession.session.appKey ?: throw FilesyncSharingException.NotSignedIn()
        val locked = filesyncKeys.getShareKey(circleId) ?: try {
            ShareKeys.lockCircleKey(appKey, ShareKeys.newCircleKey(), circleId).also { filesyncKeys.setShareKey(circleId, it) }
        } catch (e: ClientException) {
            // Another device set it first: use theirs.
            if (e.errorCode != OdinClientErrorCode.CircleShareKeyAlreadySet) throw e
            checkNotNull(filesyncKeys.getShareKey(circleId))
        }
        OwnCircleKey(locked, ShareKeys.openCircleKey(appKey, locked, circleId)).also { ownKeys[circleId] = it }
    }

    private suspend fun memberCircleKey(owner: OdinId, circleId: Uuid, self: OdinId): ByteArray = keys.withLock {
        memberKeys[owner to circleId]?.let { return@withLock it }
        val sealed = circleShareKeys.getMySealedKey(owner, circleId) ?: throw FilesyncSharingException.NotSealedYet(owner)
        val writeOnlyKey = ZkKeyStore.writeOnlyPrivateKey(FilesyncProtocol.DriveAlias) ?: error("no write-only key for the Filesync drive")
        ShareKeys.unsealCircleKey(sealed, writeOnlyKey, circleId, self).also { memberKeys[owner to circleId] = it }
    }

    // Widened in place to the declaration first; the server refuses while Filesync's own drive grant is narrower.
    private suspend fun recipientsGrant(circle: RedactedCircleDefinition): List<DrivePermission> {
        val update = circle.widenedTo(recipientsDeclared) ?: return circle.driveGrants.orEmpty()
            .mapNotNull { it.permissionedDrive }
            .filter { compareStringUuId(it.drive?.alias.orEmpty(), FilesyncProtocol.DriveAlias.toString()) }
            .flatMap { DrivePermission.fromNames(it.permission.orEmpty()) }
        asFilesync.updateCircle(update)
        return update.driveGrants.map { it.permissionedDrive }.filter { it.drive.alias == FilesyncProtocol.DriveAlias }.flatMap { it.permission.values }
    }

    private fun declaredGrant() =
        recipientsDeclared.drives.filter { compareStringUuId(it.alias, FilesyncProtocol.DriveAlias.toString()) }.flatMap { it.permissions }

    private suspend fun recipientsCircle(): Uuid = asFilesync.createCircle(
        CreateAppCircleRequest(
            name = recipientsDeclared.name,
            slug = recipientsDeclared.slug,
            description = recipientsDeclared.description,
            emoji = recipientsDeclared.emoji,
            driveGrants = recipientsDriveGrants(),
        )
    )

    private suspend fun editorsCircle(): Uuid = asFilesync.createCircle(
        CreateAppCircleRequest(
            name = "Filesync editors",
            slug = FilesyncProtocol.EditorsCircleSlug,
            description = "People who can change files you share with them through Homebase Filesync, and add files to your Filesync drive",
            driveGrants = listOf(DriveGrantRequest(PermissionedDrive(filesyncLabeledDrive.drive, DrivePermissionSet(listOf(DrivePermission.Write))))),
        )
    )

    private fun recipientsDriveGrants() =
        recipientsDeclared.drives.map { DriveGrantRequest(PermissionedDrive(filesyncLabeledDrive.drive, DrivePermissionSet(it.permissions))) }

    private suspend fun filesyncCircles(): List<CircleWithMembers> =
        connections.getCirclesWithMembers(withIndividual = true).filter { it.circle.appId == filesyncAppId }

    private suspend fun audienceCircles(): Map<Uuid, FilesyncAudience> = audiencesOf(filesyncCircles())

    /** The app's circles that files are shared with: each person's own, and the groups not disabled. */
    private fun audiencesOf(circles: List<CircleWithMembers>): Map<Uuid, FilesyncAudience> =
        circles
            .mapNotNull { c ->
                val id = Uuid.parse(c.circle.id)
                when {
                    c.circle.designation == CircleDesignation.Individual -> c.members.singleOrNull()?.let { id to FilesyncAudience.Person(it) }
                    !c.circle.disabled && c.circle.isGroup() ->
                        id to FilesyncAudience.Group(id, c.circle.name, c.members.sortedBy { it.domainName })
                    else -> null
                }
            }
            .toMap()

    private fun RedactedCircleDefinition.isGroup() = designation != CircleDesignation.Individual && slug?.matches(GROUP_SLUG) == true

    private suspend fun circleOf(audience: FilesyncAudience): Uuid? = when (audience) {
        is FilesyncAudience.Group -> audience.circleId
        is FilesyncAudience.Person -> audienceCircles().entries.firstOrNull { it.value == audience }?.key
    }

    private fun requireSignedIn() {
        if (!FilesyncSession.session.signedIn) throw FilesyncSharingException.NotSignedIn()
    }

    private fun ShareRow.access(): FilesyncAccess? = when {
        DrivePermission.Read !in permissions.values -> null
        DrivePermission.Write in permissions.values -> FilesyncAccess.Edit
        else -> FilesyncAccess.View
    }

    companion object {
        private const val PAGE = 1000
        private const val MARKER_ATTEMPTS = 3
        private const val SYNC_KEY = "sync"
        private val UNREACHED: (Exception) -> Boolean = { it.isTransientNetworkFailure() || it is ServerException }
        private val RETRY = RetryConfig(maxRetries = 3, retryOn = UNREACHED)
        private const val ADD_MANY_LIMIT = 500
        private const val PARALLEL = 8
        private const val STOP_PASSES = 3
        // Sorted by change date, a query leaves out what changed in its last instant: no order for one that says nothing is shared.
        private val BY_CREATION = QueryBatchResultOptionsRequest(sorting = QueryBatchSortField.CreatedDate)
        private val recipientsDeclared = filesyncAppRegistration.circles.single { it.slug == FilesyncProtocol.CircleSlug }
        // The recipients and editors circles' slugs never look like this; nothing else of Filesync's may.
        private val GROUP_SLUG = Regex("g[0-9a-f]{13}")
        private const val TAG = "FilesyncSharing"
        private val filesyncAppId = Uuid.parseHex(filesyncAppRegistration.appId)

        /** Every device derives the same: one marker per sharer and recipient. */
        fun markerId(sender: OdinId, recipient: OdinId): Uuid =
            Uuid.fromByteArray(HashUtil.sha256Sync("filesync-marker\n${sender.domainName.lowercase()}\n${recipient.domainName.lowercase()}".encodeToByteArray()).copyOf(16))

        /** `i` and 13 hex characters of the person's hash: within the 14-character slug limit, the same on every device. */
        fun individualSlug(person: OdinId): String =
            "i" + HashUtil.sha256Sync(person.domainName.lowercase().encodeToByteArray()).toHexString().take(13)

        internal fun groupSlug(): String = "g" + Uuid.random().toHexString().take(13)
    }
}
