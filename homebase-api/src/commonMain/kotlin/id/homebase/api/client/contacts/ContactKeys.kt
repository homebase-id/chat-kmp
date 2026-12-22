package id.homebase.api.client.contacts

import co.touchlab.kermit.Logger
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.OdinApiProviderBase
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.peer.PeerDriveKeys
import id.homebase.api.client.peer.PeerDriveQueryProvider
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.ZkSeal
import id.homebase.api.sync.database.ContactKey
import id.homebase.api.sync.database.ContactKeysWrapper
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.drop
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

    /** Their own server says there's no such drive, or none this identity may write to. */
    data object NoDrive : PeerKey

    /** A key that can't be sealed to: not a well-formed key, or one in an algorithm this app doesn't know. */
    data object Unsupported : PeerKey

    /** Couldn't tell: offline with nothing held, their server or ours out of reach, or a refusal that may be ours. */
    class Unknown(val cause: Throwable?) : PeerKey {
        override fun toString() = "Unknown"
    }
}

/** [PeerKey.Unsupported] unless only its owner holds the drive's key: sealing to one others hold shares with them too. */
fun PeerKey.privateOnly(): PeerKey =
    if (this is PeerKey.Ready && (!isZeroKnowledge || sharingModel == COLLABORATIVE)) PeerKey.Unsupported else this

fun Map<OdinId, PeerKey>.points(): Map<OdinId, ByteArray> =
    mapNotNull { (id, key) -> (key as? PeerKey.Ready)?.let { id to it.key.bytes } }.toMap()

fun Map<OdinId, PeerKey>.unsupported(): List<OdinId> = filterValues { it == PeerKey.Unsupported }.keys.toList()

class PeerKeyUnavailable(val odinId: OdinId, val drive: PeerDrive, val key: PeerKey) :
    IllegalStateException("$odinId's ${drive.appSlug}/${drive.driveSlug} key: $key")

/** What to throw for a key that isn't [PeerKey.Ready]: what kept it from being read, when something did. */
fun PeerKey.failure(odinId: OdinId, drive: PeerDrive): Throwable = (this as? PeerKey.Unknown)?.cause ?: PeerKeyUnavailable(odinId, drive, this)

/** What a keys store holds: [ContactKeysWrapper] on the device's database. */
interface ContactKeyStore {
    suspend fun driveKeys(identityId: Uuid, odinIds: Collection<String>, appSlug: String, driveSlug: String): List<ContactKey>
    suspend fun held(identityId: Uuid, odinIds: Collection<String>): Set<String>
    suspend fun versionTag(identityId: Uuid, odinId: String): Uuid?
    suspend fun replace(identityId: Uuid, odinId: String, fileVersionTag: Uuid?, fetched: Long, keys: List<ContactKey>)
    suspend fun delete(identityId: Uuid, odinId: String)
}

/**
 * The one way to get a friend's public key to seal to. A connected friend's keys are held on the device, from their
 * keys file on the Contacts drive (odin-core docs/contact-keys.md), so a send seals with no network; anyone else's,
 * and a drive their keys don't list, are asked of this identity's server.
 */
class ContactKeys internal constructor(
    private val store: ContactKeyStore,
    private val identityId: suspend () -> Uuid?,
    private val keysOf: suspend (OdinId) -> ContactKeysAnswer?,
    private val peer: PeerDriveKeys,
    private val now: () -> Long,
) {
    constructor(
        httpClient: HttpClient,
        contactsCredentials: CredentialsManager,
        store: ContactKeyStore,
        eventBus: EventBus? = null,
        scope: CoroutineScope? = null,
    ) : this(
        store,
        identityId = { contactsCredentials.getActiveCredentials()?.getIdentityId() },
        keysOf = ContactKeysProvider(httpClient, contactsCredentials)::keys,
        peer = PeerDriveKeys(PeerDriveQueryProvider(httpClient, contactsCredentials)::drivePublicKey),
        now = { Clock.System.now().toEpochMilliseconds() },
    ) {
        if (eventBus != null && scope != null) scope.launch { follow(eventBus) }
    }

    suspend fun driveKey(odinId: OdinId, drive: PeerDrive): PeerKey = driveKeys(listOf(odinId), drive).getValue(odinId)

    suspend fun driveKeys(odinIds: Collection<OdinId>, drive: PeerDrive): Map<OdinId, PeerKey> {
        val wanted = odinIds.distinct()
        if (wanted.isEmpty()) return emptyMap()
        val me = identityId() ?: return wanted.associateWith { PeerKey.Unknown(null) }
        val local = held(me, wanted, drive)
        val rest = wanted.filter { it !in local }
        val heldSets = if (rest.isEmpty()) emptySet() else store.held(me, rest.map { it.domainName })
        val asked = inChunks(rest) { odinId ->
            if (odinId.domainName in heldSets) peer.lookup(odinId, drive) else fetched(me, odinId, drive)
        }
        return wanted.associateWith { local[it] ?: asked.getValue(it) }
    }

    /** The key; throws what kept it from being read, or [PeerKeyUnavailable] when there's none. */
    suspend fun requireDriveKey(odinId: OdinId, drive: PeerDrive): PeerKey.Ready =
        driveKey(odinId, drive).let { it as? PeerKey.Ready ?: throw it.failure(odinId, drive) }

    /** After a refusal for a key their drive no longer holds: the next lookup asks this identity's server again. */
    suspend fun forget(odinId: OdinId) {
        peer.forget(odinId)
        identityId()?.let { store.delete(it, odinId.domainName) }
    }

    internal suspend fun follow(eventBus: EventBus) {
        // Its last event is replayed to every new subscriber: act on live ones only.
        eventBus.events.drop(eventBus.events.replayCache.size).collect { event ->
            when (event) {
                is BackendEvent.SessionEnded -> peer.forgetAll()
                is BackendEvent.DataEvent.BatchReceived ->
                    if (event.driveId == SystemDriveConstants.contactDrive.alias) synced(event.batchData)
                else -> {}
            }
        }
    }

    /** Takes in each keys file in [files] that changed since its keys were held. */
    internal suspend fun synced(files: List<HomebaseFile>) {
        val me = identityId() ?: return
        val byOwner = files.filter { it.fileMetadata.appData.fileType == KEYS_FILE_TYPE }
            .mapNotNull { file -> file.keysOwner()?.let { it to file } }.toMap()
        inChunks(byOwner.keys.toList()) { odinId -> takeIn(me, odinId, byOwner.getValue(odinId)) }
    }

    private suspend fun takeIn(me: Uuid, odinId: OdinId, file: HomebaseFile) {
        val versionTag = file.fileMetadata.versionTag
        if (file.fileState == FileState.Deleted) return store.delete(me, odinId.domainName)
        if (versionTag != null && store.versionTag(me, odinId.domainName) == versionTag) return
        try {
            val answer = keysOf(odinId)
            if (answer == null) store.delete(me, odinId.domainName) else keep(me, odinId, versionTag, answer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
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
            return PeerKey.Unknown(e)
        } ?: return peer.lookup(odinId, drive)
        keep(me, odinId, null, answer)
        return held(me, listOf(odinId), drive)[odinId] ?: peer.lookup(odinId, drive)
    }

    private suspend fun held(me: Uuid, odinIds: List<OdinId>, drive: PeerDrive): Map<OdinId, PeerKey> =
        store.driveKeys(me, odinIds.map { it.domainName }, drive.appSlug, drive.driveSlug)
            .groupBy { OdinId(it.odinId) }
            .mapValues { (_, rows) ->
                rows.firstOrNull { it.alg == P384 }
                    ?.let { PeerKey.Ready(PublicKey(it.alg, it.key, it.keyId), it.isZeroKnowledge, it.sharingModel) }
                    ?: PeerKey.Unsupported
            }

    private suspend fun keep(me: Uuid, odinId: OdinId, fileVersionTag: Uuid?, answer: ContactKeysAnswer) {
        val rows = answer.keys.mapNotNull { it.row(me, odinId) }
        store.replace(me, odinId.domainName, fileVersionTag, now(), rows)
    }

    private suspend fun WireKey.row(me: Uuid, odinId: OdinId): ContactKey? {
        if (retired != null || callerMayWrite == false) return null
        val bytes = runCatching { Base64.decode(key) }.getOrNull() ?: return null
        val isDriveKey = kind == DRIVE_WRITE_ONLY
        if (alg == P384 && !isP384Key(bytes, if (isDriveKey) keyId else null)) {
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

    // A drive key's id is the one a value sealed to it carries.
    private suspend fun isP384Key(bytes: ByteArray, driveKeyId: String?): Boolean {
        if (bytes.size != P384_POINT_BYTES || bytes[0] != 0x04.toByte()) return false
        if (driveKeyId != null && driveKeyId != "zkseal1:${ZkSeal.keyId(bytes)}") return false
        return try {
            ZkSeal.seal(byteArrayOf(0), bytes)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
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
        private const val P384 = "P-384"
        private const val P384_POINT_BYTES = 97
        private const val DRIVE_WRITE_ONLY = "driveWriteOnly"
    }
}

internal const val COLLABORATIVE = "collaborative"

@Serializable
internal data class ContactKeysAnswer(val format: Int = 0, val keys: List<WireKey> = emptyList())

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

    /** Null when not connected, or nothing could be had. */
    suspend fun keys(odinId: OdinId): ContactKeysAnswer? = try {
        deserialize<ContactKeysAnswer>(getChecked("/contacts/${odinId.domainName}/keys"))
    } catch (e: NotFoundException) {
        null
    }
}
