package id.homebase.chat.services.convo

import co.touchlab.kermit.Logger
import id.homebase.api.chat.GroupChanges
import id.homebase.api.chat.GroupFiles
import id.homebase.api.chat.GroupState
import id.homebase.api.chat.author
import id.homebase.api.chat.groupAdminFileUniqueId
import id.homebase.api.chat.groupChangesOf
import id.homebase.api.chat.groupChangesUniqueId
import id.homebase.api.chat.groupFiles
import id.homebase.api.chat.toFileContent
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.outbox.isLocalOnlyPlaceholder
import id.homebase.core.config.chatTargetDrive
import kotlin.uuid.Uuid

// Changes our server hasn't confirmed yet, per conversation, each as the file has them.
private val UNSENT_GROUP_CHANGES_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000b0104")

/** One we made for a file that's missing. It names us as its author, which says nothing. */
internal fun HomebaseFile.isStandIn() =
    isLocalOnlyPlaceholder && ChatProtocol.isPendingSendTag !in fileMetadata.localAppData?.tags.orEmpty()

/** Who really made one of a group's files, null when we only have a stand-in for it. */
internal fun HomebaseFile.creator(me: OdinId): OdinId? = author(me).takeUnless { isStandIn() }

/** This device has only a stand-in for the group's file, for a change that has to go into the file itself. */
class GroupFileMissingException : IllegalStateException("only a stand-in for the group's file")

/** A group as this device has it: what its files say, and what changed since. */
class LoadedGroup(
    shown: GroupFiles?,
    /** [shown] to judge changes by, null when that's a stand-in that knows no admins. */
    val files: GroupFiles?,
    val changes: GroupChanges,
    internal val conversationFile: HomebaseFile?,
    internal val changesFile: HomebaseFile?,
) {
    /** Null when nothing has changed in it: then the files say it all. */
    val state: GroupState? = changes.takeIf { !it.isEmpty && (shown != null || it.whole != null) }?.on(shown)

    /** False while we only have a guess at who runs the group. */
    val knowsAdmins: Boolean get() = changes.knowsAdmins(files)
}

class GroupChangesReader(private val credentialsManager: CredentialsManager, private val dbm: DatabaseManager) {
    private val chatDrive = chatTargetDrive.alias

    /** [conversationFile] when the caller has it already. */
    suspend fun load(conversationId: Uuid, conversationFile: HomebaseFile? = null): LoadedGroup {
        val changesId = groupChangesUniqueId(conversationId)
        val adminId = groupAdminFileUniqueId(conversationId)
        val files = filesById(listOfNotNull(changesId, adminId, conversationId.takeIf { conversationFile == null }))
        return loaded(conversationFile ?: files[conversationId], files[adminId], files[changesId], unsent()[conversationId])
    }

    /** The ones of [conversationFiles] something has changed in, by conversation. */
    suspend fun changedGroups(conversationFiles: Collection<HomebaseFile>): Map<Uuid, GroupState> {
        val groups = conversationFiles.filter { it.isTaggedGroup() }.associateBy { it.fileMetadata.appData.uniqueId }
        val changesIds = groups.keys.filterNotNull().associateWith { groupChangesUniqueId(it) }
        val changesFiles = filesById(changesIds.values)
        val unsent = unsent()
        val adminIds = changesIds.filter { (id, changesId) -> changesId in changesFiles || id in unsent }.keys.associateWith { groupAdminFileUniqueId(it) }
        val adminFiles = filesById(adminIds.values)
        return adminIds.mapNotNull { (id, adminId) ->
            loaded(groups[id], adminFiles[adminId], changesFiles[changesIds[id]], unsent[id]).state?.let { id to it }
        }.toMap()
    }

    /** The ones of [conversationIds] this device has changes for. */
    suspend fun changedIds(conversationIds: Collection<Uuid>): Set<Uuid> {
        val changesFiles = filesById(conversationIds.map { groupChangesUniqueId(it) })
        val unsent = unsent()
        return conversationIds.filterTo(mutableSetOf()) { it in unsent || changesFiles[groupChangesUniqueId(it)]?.let(::changesIn) != null }
    }

    private suspend fun filesById(uniqueIds: Collection<Uuid>): Map<Uuid?, HomebaseFile> =
        dbm.driveMainIndex.selectHomebaseFilesByUniqueIds(credentialsManager.requireActiveCredentials().getIdentityId(), chatDrive, uniqueIds)
            .associateBy { it.fileMetadata.appData.uniqueId }

    private suspend fun loaded(conversationFile: HomebaseFile?, adminFile: HomebaseFile?, changesFile: HomebaseFile?, unsent: GroupChanges?): LoadedGroup {
        val files = conversationFile?.let { groupFiles(it, adminFile, it.creator(credentialsManager.requireActiveDomain())) }
        return LoadedGroup(
            shown = files,
            files = files?.takeUnless { conversationFile.isStandIn() && !it.knowsAdmins },
            changes = (changesFile?.let(::changesIn) ?: GroupChanges()) + (unsent ?: GroupChanges()),
            conversationFile = conversationFile,
            changesFile = changesFile,
        )
    }

    internal suspend fun unsent(): Map<Uuid, GroupChanges> {
        val stored = dbm.keyValue.selectByKey(UNSENT_GROUP_CHANGES_KEY)?.data_ ?: return emptyMap()
        return try {
            OdinSystemSerializer.deserialize<Map<String, String>>(stored.decodeToString())
                .entries.associate { (id, content) -> Uuid.parse(id) to groupChangesOf(content) }
        } catch (e: Exception) {
            Logger.e(tag = "GroupChanges", throwable = e) { "unreadable unsent group changes" }
            emptyMap()
        }
    }

    internal suspend fun saveUnsent(unsent: Map<Uuid, GroupChanges>) {
        if (unsent.isEmpty()) {
            dbm.keyValue.deleteByKey(UNSENT_GROUP_CHANGES_KEY)
            return
        }
        val content = unsent.entries.associate { (id, changes) -> id.toString() to changes.toFileContent() }
        dbm.keyValue.upsertValue(UNSENT_GROUP_CHANGES_KEY, OdinSystemSerializer.serialize(content).encodeToByteArray())
    }
}

/** Null for one that can't be read, or is deleted. */
internal fun changesIn(file: HomebaseFile): GroupChanges? {
    val content = file.fileMetadata.appData.content?.takeIf { it.isNotEmpty() && !file.isSoftDeleted() } ?: return null
    return try {
        groupChangesOf(content)
    } catch (e: Exception) {
        Logger.w(tag = "GroupChanges", throwable = e) { "unreadable group changes file ${file.fileId}" }
        null
    }
}
