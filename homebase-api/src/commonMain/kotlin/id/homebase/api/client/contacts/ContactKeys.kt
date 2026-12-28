package id.homebase.api.client.contacts

import co.touchlab.kermit.Logger
import id.homebase.api.client.ClientException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.errorCodeEnum
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.peer.PeerDriveKeys
import id.homebase.api.client.peer.PeerDriveQueryProvider
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.Md5
import id.homebase.api.crypto.ZkSeal
import id.homebase.api.sync.database.ContactKey
import id.homebase.api.youauth.DriveSharingModel
import id.homebase.api.sync.database.ContactKeysWrapper
import id.homebase.api.sync.database.DatabaseManager
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.uuid.Uuid

/** A drive on another identity, by the slugs its app and the drive are registered under there. */
data class PeerDrive(val appSlug: String, val driveSlug: String) {
    companion object {
        val Chat = PeerDrive("chat", "chat")
    }
}

class PublicKey(val alg: String, val bytes: ByteArray, val keyId: String)

/** A friend's key to one of their drives. */
sealed interface PeerKey {
    class Ready(val key: PublicKey, val isZeroKnowledge: Boolean, val sharingModel: String?) : PeerKey

    /** Their own server says there's no such drive, or they aren't connected. */
    data object NoDrive : PeerKey

    /** A key that can't be sealed to: not a well-formed key, or one in an algorithm this app doesn't know. */
    data object Unsupported : PeerKey

    /** Couldn't tell: offline with nothing held, their server or ours out of reach, or a refusal that may be ours. */
    class Unknown(val cause: Throwable?) : PeerKey {
        override fun toString() = "Unknown"
    }
}

/** [PeerKey.Unsupported] unless only its owner holds the drive's key: sealing to one others hold shares with them too. */
internal fun PeerKey.privateOnly(): PeerKey =
    if (this is PeerKey.Ready && (!isZeroKnowledge || sharingModel == DriveSharingModel.Collaborative.wire)) PeerKey.Unsupported else this

/** Why a member isn't sealed to yet: each app's upkeep seals them once it can. */
enum class SealWait {
    NoDrive,

    /** Their drive isn't private yet, or its key isn't one this app can seal to: they need to update. */
    NotPrivate,

    /** Their server or ours couldn't say. */
    Unreachable,
}

/** The private drive keys to seal to now, and why each other member waits. */
class SealTargets(val points: Map<OdinId, ByteArray>, val waiting: Map<OdinId, SealWait>)

/** The one rule every app seals a circle's key to its members by: only to a drive only its owner holds the key of. */
suspend fun ContactKeys.privateDriveKeys(members: Collection<OdinId>, drive: PeerDrive): SealTargets {
    val points = mutableMapOf<OdinId, ByteArray>()
    val waiting = mutableMapOf<OdinId, SealWait>()
    driveKeys(members, drive).forEach { (member, key) ->
        when (val private = key.privateOnly()) {
            is PeerKey.Ready -> points[member] = private.key.bytes
            PeerKey.NoDrive -> waiting[member] = SealWait.NoDrive
            PeerKey.Unsupported -> waiting[member] = SealWait.NotPrivate
            is PeerKey.Unknown -> waiting[member] = SealWait.Unreachable
        }
    }
    return SealTargets(points, waiting)
}

class PeerKeyUnavailable(val odinId: OdinId, val drive: PeerDrive, val key: PeerKey) :
    IllegalStateException("$odinId's ${drive.appSlug}/${drive.driveSlug} key: $key")

/** What to throw for a key that isn't [PeerKey.Ready]: what kept it from being read, when something did. */
fun PeerKey.failure(odinId: OdinId, drive: PeerDrive): Throwable = (this as? PeerKey.Unknown)?.cause ?: PeerKeyUnavailable(odinId, drive, this)

/**
 * The one way to get a friend's public key to seal to. A connected friend's keys are held on the device, from their
 * keys file on the Contacts drive (odin-core docs/contact-keys.md), so a send seals with no network; a drive their
 * keys don't list is asked of their server each time.
 */
class ContactKeys internal constructor(
    private val store: ContactKeysWrapper,
    private val identityId: suspend () -> Uuid?,
    private val keysOf: suspend (OdinId) -> ContactKeysAnswer?,
    private val peer: PeerDriveKeys,
    private val now: () -> Long,
) {
    constructor(
        httpClient: HttpClient,
        credentials: CredentialsManager,
        database: DatabaseManager,
        eventBus: EventBus? = null,
        scope: CoroutineScope? = null,
    ) : this(
        database.contactKeys,
        identityId = { credentials.getActiveCredentials()?.getIdentityId() },
        keysOf = ContactKeysProvider(httpClient, credentials)::keys,
        peer = PeerDriveKeys(PeerDriveQueryProvider(httpClient, credentials)::drivePublicKey),
        now = { Clock.System.now().toEpochMilliseconds() },
    ) {
        if (eventBus != null && scope != null) scope.launch { follow(eventBus, scope) }
    }

    suspend fun driveKey(odinId: OdinId, drive: PeerDrive): PeerKey = driveKeys(listOf(odinId), drive).getValue(odinId)

    private class Answer(val at: Long, val key: PeerKey)

    private val answers = MutableStateFlow<Map<Triple<Uuid, OdinId, PeerDrive>, Answer>>(emptyMap())

    /** Someone whose key isn't on the device is asked for it at most once in [askAgainAfter]: their last answer counts until then. */
    suspend fun driveKeys(odinIds: Collection<OdinId>, drive: PeerDrive, askAgainAfter: Duration = Duration.ZERO): Map<OdinId, PeerKey> {
        val wanted = odinIds.distinct()
        if (wanted.isEmpty()) return emptyMap()
        val me = identityId() ?: return wanted.associateWith { PeerKey.Unknown(null) }
        val held = held(me, wanted, drive)
        val known = held + (wanted - held.keys).mapNotNull { odinId ->
            answers.value[Triple(me, odinId, drive)]
                ?.takeIf { now() - it.at in 0 until askAgainAfter.inWholeMilliseconds }
                ?.let { odinId to it.key }
        }
        val rest = wanted.filter { it !in known }
        val heldSets = if (rest.isEmpty()) emptySet() else store.held(me, rest.map { it.domainName })
        val asked = inChunks(rest) { odinId ->
            if (odinId.domainName in heldSets) peer.lookup(odinId, drive) else fetched(me, odinId, drive)
        }
        // Our server answers 400 when theirs doesn't answer; its own trouble, or our connection's, says nothing about them.
        val theirs = asked.filterValues { it !is PeerKey.Unknown || it.cause is ClientException }
        if (theirs.isNotEmpty()) answers.update { it + theirs.map { (odinId, key) -> Triple(me, odinId, drive) to Answer(now(), key) } }
        return wanted.associateWith { known[it] ?: asked.getValue(it) }
    }

    /** The key; throws what kept it from being read, or [PeerKeyUnavailable] when there's none. */
    suspend fun requireDriveKey(odinId: OdinId, drive: PeerDrive): PeerKey.Ready =
        driveKey(odinId, drive).let { it as? PeerKey.Ready ?: throw it.failure(odinId, drive) }

    /** The next lookup asks anew. After a refusal for a key their drive no longer holds, our server has renewed their keys file first. */
    suspend fun forget(odinId: OdinId) {
        identityId()?.let { drop(it, odinId.domainName) }
    }

    private suspend fun drop(me: Uuid, odinId: String) {
        store.delete(me, odinId)
        answers.update { all -> all.filterKeys { (identity, friend, _) -> identity != me || friend.domainName != odinId } }
    }

    private suspend fun follow(eventBus: EventBus, scope: CoroutineScope) {
        // Its last event is replayed to every new subscriber: act on live ones only.
        eventBus.events.drop(eventBus.events.replayCache.size).collect { event ->
            // Off the collector: a first sync's keys files would hold every later event behind their calls.
            if (event is BackendEvent.DataEvent.BatchReceived && event.driveId == SystemDriveConstants.contactDrive.alias) {
                scope.launch { synced(event.batchData) }
            }
        }
    }

    /** Takes in each keys file in [files] that changed since its keys were held. */
    internal suspend fun synced(files: List<HomebaseFile>) {
        val me = identityId() ?: return
        val (deleted, live) = files.filter { it.fileMetadata.appData.fileType == KEYS_FILE_TYPE }.partition { it.fileState == FileState.Deleted }
        // A deleted file's content is gone: its group id, the contact's id, names whose keys these were.
        val gone = deleted.mapNotNull { it.fileMetadata.appData.groupId }.toSet()
        if (gone.isNotEmpty()) store.allHeld(me).filter { Md5.toGuidId(it) in gone }.forEach { drop(me, it) }
        val byOwner = live.mapNotNull { file -> file.keysOwner()?.let { it to file } }.toMap()
        if (byOwner.isEmpty()) return
        val held = store.versionTags(me, byOwner.keys.map { it.domainName })
        inChunks(byOwner.keys.toList()) { odinId -> takeIn(me, odinId, byOwner.getValue(odinId), held[odinId.domainName]) }
    }

    private suspend fun takeIn(me: Uuid, odinId: OdinId, file: HomebaseFile, heldVersionTag: Uuid?) {
        val versionTag = file.fileMetadata.versionTag
        if (versionTag != null && heldVersionTag == versionTag) return
        try {
            val answer = keysOf(odinId)?.takeIf { it.format == FORMAT }
            if (answer == null) drop(me, odinId.domainName) else keep(me, odinId, answer, versionTag)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Dropped, not kept stale: the next lookup reads them again.
            drop(me, odinId.domainName)
            Logger.w(e, TAG) { "$odinId's keys not read after their keys file changed" }
        }
    }

    private suspend fun fetched(me: Uuid, odinId: OdinId, drive: PeerDrive): PeerKey {
        val answer = try {
            keysOf(odinId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e, TAG) { "$odinId's keys not read" }
            return peer.lookup(odinId, drive)
        } ?: return PeerKey.NoDrive
        if (answer.format != FORMAT) return peer.lookup(odinId, drive)
        val rows = keep(me, odinId, answer).filter { it.isKeyOf(drive) }
        return if (rows.isEmpty()) peer.lookup(odinId, drive) else rows.toPeerKey()
    }

    private suspend fun held(me: Uuid, odinIds: List<OdinId>, drive: PeerDrive): Map<OdinId, PeerKey> =
        store.driveKeys(me, odinIds.map { it.domainName }, drive.appSlug, drive.driveSlug)
            .groupBy { OdinId(it.odinId) }
            .mapValues { (_, rows) -> rows.toPeerKey() }

    private fun ContactKey.isKeyOf(drive: PeerDrive) = kind == DRIVE_WRITE_ONLY && appSlug == drive.appSlug && driveSlug == drive.driveSlug

    private fun List<ContactKey>.toPeerKey(): PeerKey =
        firstOrNull { it.alg == P384 }?.let { PeerKey.Ready(PublicKey(it.alg, it.key, it.keyId), it.isZeroKnowledge, it.sharingModel) }
            ?: PeerKey.Unsupported

    private suspend fun keep(me: Uuid, odinId: OdinId, answer: ContactKeysAnswer, syncedVersionTag: Uuid? = null): List<ContactKey> {
        val rows = answer.keys.mapNotNull { it.row(me, odinId) }
        store.replace(me, odinId.domainName, answer.versionTag ?: syncedVersionTag, now(), rows)
        return rows
    }

    private suspend fun WireKey.row(me: Uuid, odinId: OdinId): ContactKey? {
        if (retired != null || callerMayWrite == false) return null
        val bytes = runCatching { Base64.decode(key) }.getOrNull() ?: return null
        val idMatches = kind != DRIVE_WRITE_ONLY || keyId == ZkSeal.driveKeyId(bytes)
        if (alg == P384 && !(idMatches && ZkSeal.canSealTo(bytes))) {
            Logger.w(tag = TAG) { "$odinId's $kind key ${appSlug.orEmpty()}/${driveSlug.orEmpty()} isn't one to seal to; not kept" }
            return null
        }
        return ContactKey(
            identityId = me,
            odinId = odinId.domainName,
            kind = kind,
            appSlug = appSlug.orEmpty(),
            driveSlug = driveSlug.orEmpty(),
            alg = alg,
            key = bytes,
            keyId = keyId,
            isZeroKnowledge = isZeroKnowledge == true,
            sharingModel = (sharingModel as? JsonPrimitive)?.contentOrNull,
        )
    }

    private fun HomebaseFile.keysOwner(): OdinId? = runCatching {
        OdinId(Json.parseToJsonElement(fileMetadata.appData.content!!).jsonObject.getValue("odinId").jsonPrimitive.content)
    }.getOrNull()

    private suspend fun <T> inChunks(odinIds: List<OdinId>, each: suspend (OdinId) -> T): Map<OdinId, T> =
        odinIds.chunked(PARALLEL).flatMap { chunk ->
            coroutineScope { chunk.map { odinId -> async { odinId to each(odinId) } }.awaitAll() }
        }.toMap()

    companion object {
        const val KEYS_FILE_TYPE = 101
        private const val TAG = "ContactKeys"
        private const val PARALLEL = 8
        private const val FORMAT = 1
        private const val DRIVE_WRITE_ONLY = "driveWriteOnly"
    }
}

internal const val P384 = "P-384"

@Serializable
internal data class ContactKeysAnswer(val format: Int = 0, val keys: List<WireKey> = emptyList(), val versionTag: Uuid? = null)

@Serializable
internal data class WireKey(
    val kind: String = "",
    val alg: String = "",
    val key: String = "",
    val keyId: String = "",
    val appSlug: String? = null,
    val driveSlug: String? = null,
    val isZeroKnowledge: Boolean? = null,
    val sharingModel: JsonElement? = null,
    val callerMayWrite: Boolean? = null,
    val retired: JsonElement? = null,
)

/** `GET /api/v2/contacts/{odinId}/keys`: a connected identity's keys file, asked of them first when there is none. */
internal class ContactKeysProvider(httpClient: HttpClient, credentialsManager: CredentialsManager) :
    OdinApiProviderBase(httpClient, credentialsManager) {

    /** Null when they aren't connected; any other failure is thrown. */
    suspend fun keys(odinId: OdinId): ContactKeysAnswer? = try {
        deserialize<ContactKeysAnswer>(getChecked("/contacts/${odinId.domainName}/keys"))
    } catch (e: NotFoundException) {
        if (e.problem?.errorCodeEnum() == OdinClientErrorCode.NotAConnectedIdentity) null else throw e
    }
}
