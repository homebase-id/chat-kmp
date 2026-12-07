package id.homebase.core.ui.screens.filesync

import androidx.compose.runtime.Immutable
import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.shares.ShareRow
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.files.FileVersionTag
import id.homebase.api.client.drives.files.PayloadHash
import id.homebase.api.client.drives.files.PayloadHashAlgorithm
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.youauth.DrivePermission
import id.homebase.core.filesync.FilesyncProtocol
import id.homebase.core.filesync.FilesyncRoleFolder
import id.homebase.core.util.FileKind
import id.homebase.core.util.fileKindOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlin.math.roundToLong
import kotlin.uuid.Uuid
import id.homebase.api.common.OdinId

/** A Finder tag; [colour] is Finder's 1 grey … 7 orange, or null for none. */
@Immutable
data class FilesyncTag(val name: String, val colour: Int?)

@Immutable
data class FilesyncNode(
    val nodeId: Uuid,
    val parentId: Uuid,
    val isFolder: Boolean,
    val name: String,
    val modifiedMs: Long?,
    val sizeBytes: Long?,
    val addedMs: Long = 0,
    val removed: Boolean = false,
    val createdMs: Long? = null,
    val executable: Boolean = false,
    val tags: List<FilesyncTag> = emptyList(),
    val uploadedMs: Long? = null,
    val hashAlgorithm: PayloadHashAlgorithm? = null,
    /** When its current version was written (the header's versionUpdated); null when the server didn't say. */
    val versionMs: Long? = null,
    /** Who put it here, when that isn't the drive's owner: a connection or a group member. */
    val addedBy: OdinId? = null,
) {
    // Once per node: search and sorting compare these on every keystroke, and neither is free on the web.
    internal val nameKey: String = FilesyncNames.key(name)
    internal val kind: FileKind? = if (isFolder) null else fileKindOf(null, name)
    internal val role: FilesyncRoleFolder? = if (isFolder) FilesyncRoleFolder.of(nodeId) else null
    internal val isDesktops: Boolean = isFolder && nodeId == FilesyncProtocol.DesktopsNodeId
    internal val topRank: Int? = role?.ordinal ?: if (isDesktops) FilesyncRoleFolder.entries.size else null
    internal val isTopFolder: Boolean get() = topRank != null
    /** One computer's Desktop: a folder in Desktops, known by where it is (its id is the computer's own). */
    internal val isComputerDesktop: Boolean get() = isFolder && parentId == FilesyncProtocol.DesktopsNodeId && !isTopFolder
    /** A folder computers sync in place, so it stays where it is; a top one is never deleted, a computer's Desktop only when empty. */
    internal val isSpecial: Boolean get() = isTopFolder || isComputerDesktop
    /** A top folder moved below the top before it was pinned may go back to the top; Recovered files is only moved out of. */
    internal val movable: Boolean
        get() = !isComputerDesktop && !(isTopFolder && parentId == FilesyncProtocol.RootNodeId) && nodeId != FilesyncProtocol.RecoveredFilesNodeId

    /** A folder things may be moved into: not Recovered files, not a state folder, and not from a newer content version. */
    internal fun takesMoves(writable: Boolean): Boolean =
        isFolder && removedMs == null && writable && nodeId != FilesyncProtocol.RecoveredFilesNodeId && !notOnComputers

    internal val notOnComputers: Boolean = nameKey == FilesyncNames.stateFolderKey

    /** Its removal's time while in Recently deleted; unknown is the newest, never purged. */
    val removedMs: Long? get() = if (removed) versionMs ?: Long.MAX_VALUE else null

    /** [removedMs] to show, null when unknown. */
    val shownRemovedMs: Long? get() = versionMs?.takeIf { removed }
}

/** What a download of a file node needs. */
class FilesyncPayload(
    val fileId: Uuid,
    val payloadKey: KeyHeader,
    val hash: PayloadHash,
)

/** What a write to a node needs; kept out of [FilesyncNode] so UI state carries no keys. [content] is kept whole so a write loses no key. */
class FilesyncHandle(
    val fileId: Uuid,
    val versionTag: Uuid?,
    val fileType: Int,
    val keyHeader: KeyHeader,
    val content: JsonObject,
    val payload: FilesyncPayload?,
    version: Int = CONTENT_VERSION,
    /** What the file's comments are grouped by. */
    val globalTransitId: Uuid? = null,
    /** On a file another identity shares: each share it reaches this identity through, the one it was read through first. */
    val shares: List<ShareRow> = emptyList(),
) {
    val fileVersionTag: FileVersionTag? get() = versionTag?.let { FileVersionTag(fileId, it) }

    /** A node from a newer content version is shown but never changed. */
    val writable = version == CONTENT_VERSION

    /** Another identity's node this one may change: shared with it with Edit, and one a member's write can name. */
    val editable: Boolean get() = writable && globalTransitId != null && shares.any { DrivePermission.Write in it.permissions.values }
}

/** The typed part of a node's encrypted appData.content; [mtime] and [size] are for files only. */
@Serializable
internal data class FilesyncNodeContent(
    val v: Int = 0,
    val name: String? = null,
    val mtime: Long? = null,
    val size: Long? = null,
)

/** The one file [this] is, which goes out as itself; anything else goes out as a ZIP. */
internal val List<FilesyncNode>.singleFile: FilesyncNode? get() = singleOrNull()?.takeIf { !it.isFolder }

// filesync wrote it to removed nodes before 2026-10-15; it means nothing now, and a write leaves it out.
internal const val REMOVAL_KEY = "rm"

internal const val CONTENT_VERSION = 1

private const val TAG = "FilesyncNode"

/** [addedByOtherThan] is the drive's owner: a node another identity sent says so ([FilesyncNode.addedBy]). */
internal fun HomebaseFile.toFilesyncNode(addedByOtherThan: OdinId? = null): Pair<FilesyncNode, FilesyncHandle>? {
    val appData = fileMetadata.appData
    val isFolder = when (appData.fileType) {
        FilesyncProtocol.FolderFileType -> true
        FilesyncProtocol.FileFileType -> false
        else -> return null
    }
    val nodeId = appData.uniqueId ?: return null
    if (!serverFileIsEncrypted) {
        Logger.w(tag = TAG) { "skipping node $nodeId: not encrypted" }
        return null
    }
    val raw = runCatching { OdinSystemSerializer.json.parseToJsonElement(appData.content.orEmpty()).jsonObject }.getOrNull()
    val content = raw?.let { runCatching { OdinSystemSerializer.json.decodeFromJsonElement(FilesyncNodeContent.serializer(), it) }.getOrNull() }
    val name = content?.name?.takeIf { content.v >= 1 && FilesyncNames.isValid(it) }
    // Without its size a file's padded stored size would be taken for it, and every download would fail its hash.
    if (raw == null || name == null || (!isFolder && content.size == null)) {
        Logger.w(tag = TAG) { "skipping node $nodeId: unreadable content" }
        return null
    }

    val descriptor = if (isFolder) null else fileMetadata.getPayloadDescriptor(FilesyncProtocol.PayloadKey)
    val payload = if (isFolder) null else {
        val iv = descriptor?.iv?.bytes
        val hash = descriptor?.hash
        if (iv == null || hash == null) {
            Logger.w(tag = TAG) { "skipping file $nodeId: no hashed ${FilesyncProtocol.PayloadKey} payload" }
            return null
        }
        FilesyncPayload(fileId, KeyHeader(iv, keyHeader.aesKey), hash)
    }

    val node = FilesyncNode(
        nodeId = nodeId,
        parentId = appData.groupId ?: FilesyncProtocol.RootNodeId,
        isFolder = isFolder,
        name = name,
        modifiedMs = content.mtime,
        sizeBytes = content.size,
        addedMs = fileMetadata.created.milliseconds,
        removed = appData.archivalStatus == ArchivalStatus.Removed,
        createdMs = epochMs(raw["ct"]),
        executable = (raw["x"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true,
        tags = tagsOf(raw),
        uploadedMs = descriptor?.lastModified,
        hashAlgorithm = payload?.hash?.knownAlgorithm,
        versionMs = fileMetadata.versionUpdated?.milliseconds,
        addedBy = fileMetadata.senderOdinId?.takeIf { addedByOtherThan != null && !it.domainName.equals(addedByOtherThan.domainName, ignoreCase = true) },
    )
    val fileType = if (isFolder) FilesyncProtocol.FolderFileType else FilesyncProtocol.FileFileType
    return node to FilesyncHandle(fileId, fileMetadata.versionTag, fileType, keyHeader, raw, payload, content.v, fileMetadata.globalTransitId, shares.orEmpty())
}

/** A time in Unix ms as filesync writes it: an int, or a finite float rounded; anything else is none. */
private fun epochMs(element: JsonElement?): Long? =
    (element as? JsonPrimitive)?.takeIf { !it.isString }?.let { p ->
        p.longOrNull ?: p.doubleOrNull?.takeIf { it.isFinite() }?.roundToLong()
    }

/** Entries without a string name are skipped and an unknown colour is none, as filesync reads them; one per name, sorted by name. */
private fun tagsOf(content: JsonObject): List<FilesyncTag> =
    (content["tags"] as? JsonArray).orEmpty()
        .mapNotNull { entry ->
            val tag = entry as? JsonObject ?: return@mapNotNull null
            val name = (tag["n"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content ?: return@mapNotNull null
            val colour = (tag["c"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { FinderTagColors.of(it) != null }
            FilesyncTag(name, colour)
        }
        .distinctSorted()

private val TopFolderIds: List<Uuid> = FilesyncRoleFolder.entries.map { it.nodeId } + FilesyncProtocol.DesktopsNodeId

/**
 * The special folders deleting [nodes] would take, selected or anywhere below a selected folder, that stay: every top
 * folder, and a computer's Desktop that holds anything. [find] gives the live nodes among some ids.
 */
internal suspend fun specialFoldersInUse(
    nodes: List<FilesyncNode>,
    find: suspend (Collection<Uuid>) -> Collection<FilesyncNode>,
    holding: suspend (List<Uuid>) -> Set<Uuid>,
): FilesyncKept {
    val selectedFor = nodes.filter { it.isSpecial }.associateWithTo(mutableMapOf()) { it.nodeId }
    val folders = nodes.filter { it.isFolder && !it.isSpecial }.mapTo(mutableSetOf()) { it.nodeId }
    if (folders.isNotEmpty()) {
        // Desktops could be moved until it was pinned, so one may sit inside a plain folder.
        val selected = nodes.mapTo(mutableSetOf()) { it.nodeId }
        for (folder in find(TopFolderIds)) {
            if (folder.nodeId in selected || !folder.isTopFolder) continue
            var up = folder.parentId
            val walked = mutableSetOf<Uuid>()
            while (up != FilesyncProtocol.RootNodeId && walked.add(up)) {
                if (up in folders) {
                    selectedFor[folder] = up
                    break
                }
                up = find(listOf(up)).firstOrNull()?.parentId ?: break
            }
        }
    }
    if (selectedFor.isEmpty()) return FilesyncKept(emptyList(), nodes)
    val staying = keptOf(selectedFor.keys, holding)
    val kept = selectedFor.filterKeys { it.nodeId in staying }
    return FilesyncKept(kept.keys.toList(), rest = nodes.filter { it.nodeId !in kept.values })
}

/** Of [special], the ids that stay: a top folder always, since a computer makes it again; any other only while it holds something. */
internal suspend fun keptOf(special: Collection<FilesyncNode>, holding: suspend (List<Uuid>) -> Set<Uuid>): Set<Uuid> {
    val asked = special.filter { !it.isTopFolder }.map { it.nodeId }
    return special.filter { it.isTopFolder }.mapTo(mutableSetOf()) { it.nodeId } + if (asked.isEmpty()) emptySet() else holding(asked)
}
