package id.homebase.chat.services.convo

import co.touchlab.kermit.Logger
import id.homebase.api.chat.GROUP_CHANGES_FILE_TYPE
import id.homebase.api.chat.GroupChanges
import id.homebase.api.chat.GroupFiles
import id.homebase.api.chat.GroupState
import id.homebase.api.chat.author
import id.homebase.api.chat.groupAdminFileUniqueId
import id.homebase.api.chat.groupChangesIn
import id.homebase.api.chat.groupChangesOf
import id.homebase.api.chat.groupChangesUniqueId
import id.homebase.api.chat.groupFiles
import id.homebase.api.chat.isOurs
import id.homebase.api.chat.toFileContent
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.outbox.isLocalOnlyPlaceholder
import id.homebase.core.config.chatTargetDrive
import kotlin.uuid.Uuid

// Changes our server hasn't confirmed yet, per conversation, each as the file has them.
internal val UNSENT_GROUP_CHANGES_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000b0104")

// Conversations with a change that was refused before we knew from the group's own files who runs it.
private val WAITING_GROUPS_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000b0106")

/** One we made for a file that's missing. It names us as its author, which says nothing. */
internal fun HomebaseFile.isStandIn() =
    isLocalOnlyPlaceholder && ChatProtocol.isPendingSendTag !in fileMetadata.localAppData?.tags.orEmpty()

/** Who really made one of a group's files, null when we only have a stand-in for it. */
internal fun HomebaseFile.creator(me: OdinId): OdinId? = author(me).takeUnless { isStandIn() }

/** This device has only a stand-in for the group's file, for a change that has to go into the file itself. */
class GroupFileMissingException : IllegalStateException("only a stand-in for the group's file")

/** A group as this device has it: what its files say, and what changed since. */
class LoadedGroup(
    val conversationFile: HomebaseFile?,
    val files: GroupFiles?,
    val changes: GroupChanges = GroupChanges(),
    internal val changesFile: HomebaseFile? = null,
    /** Someone else's, where ours has to go. */
    internal val inTheWay: HomebaseFile? = null,
    internal val inFile: GroupChanges = GroupChanges(),
    /** Named by a real file of the group, not by a stand-in. */
    internal val hasRealAdmins: Boolean = false,
) {
    /** Null when there's nothing to read it from. */
    val state: GroupState? = when {
        conversationFile?.isTaggedGroup() == false -> files?.group
        files == null && changes.whole == null -> null
        else -> changes.on(files)
    }

    /** Since when [me] is out of the group; null when no change says so. */
    fun outSince(me: OdinId): UnixTimeUtc? {
        val ours = changes.people[me]?.member
        val at = if (ours != null) ours.at.takeIf { !ours.value } else changes.whole?.takeIf { me !in it.value.members }?.at
        return at?.let(::UnixTimeUtc)
    }
}

/** The group as [conversationFile] alone has it. */
internal fun groupIn(conversationFile: HomebaseFile, me: OdinId): GroupState? {
    // An old-style group has no other files, and nobody but us to fall back on.
    val creator = if (conversationFile.isTaggedGroup()) conversationFile.creator(me) else conversationFile.author(me)
    return LoadedGroup(conversationFile, groupFiles(conversationFile, adminFile = null, creator)).state
}

class GroupChangesReader(private val credentialsManager: CredentialsManager, private val dbm: DatabaseManager) {
    private val chatDrive = chatTargetDrive.alias

    /** [conversationFile] when the caller has it already. */
    suspend fun load(conversationId: Uuid, conversationFile: HomebaseFile? = null): LoadedGroup =
        load(setOf(conversationId), unsent(), listOfNotNull(conversationFile)).getValue(conversationId)

    internal suspend fun load(
        conversationIds: Set<Uuid>,
        unsent: Map<Uuid, GroupChanges>,
        conversationFiles: List<HomebaseFile> = emptyList(),
    ): Map<Uuid, LoadedGroup> {
        val known = conversationFiles.associateBy { it.fileMetadata.appData.uniqueId }
        val missing = conversationIds.filter { it !in known }
        val adminIds = conversationIds.associateWith { groupAdminFileUniqueId(it) }
        val changesIds = conversationIds.associateWith { groupChangesUniqueId(it) }
        val files = dbm.driveMainIndex
            .selectHomebaseFilesByUniqueIds(identityId(), chatDrive, missing + adminIds.values + changesIds.values)
            .associateBy { it.fileMetadata.appData.uniqueId }
        return conversationIds.associateWith {
            loaded(known[it] ?: files[it], files[adminIds.getValue(it)], files[changesIds.getValue(it)], unsent[it])
        }
    }

    /** Every tagged group of [conversationFiles], by conversation. */
    suspend fun loadAll(conversationFiles: List<HomebaseFile>): Map<Uuid?, LoadedGroup> {
        val files = dbm.driveMainIndex
            .selectHomebaseFilesByFileTypes(identityId(), chatDrive, listOf(ChatProtocol.ConversationAdminFileType, GROUP_CHANGES_FILE_TYPE))
        val (changesFiles, adminFiles) = files.partition { it.fileMetadata.appData.fileType == GROUP_CHANGES_FILE_TYPE }
        val me = credentialsManager.requireActiveDomain()
        val changesById = changesFiles.filter { it.isOurs(me) }.associateBy { it.changedConversationId() }
        val adminById = adminFiles.associateBy { it.fileMetadata.appData.groupId }
        val unsent = unsent()
        return conversationFiles.filter { it.isTaggedGroup() }.associate {
            val id = it.fileMetadata.appData.uniqueId
            id to loaded(it, adminById[id], changesById[id], unsent[id])
        }
    }

    private suspend fun identityId() = credentialsManager.requireActiveCredentials().getIdentityId()

    private suspend fun loaded(conversationFile: HomebaseFile?, adminFile: HomebaseFile?, changesFile: HomebaseFile?, unsent: GroupChanges?): LoadedGroup {
        val me = credentialsManager.requireActiveDomain()
        val inFile = changesFile?.let { groupChangesIn(it, me) } ?: GroupChanges()
        val files = conversationFile?.let { groupFiles(it, adminFile, it.creator(me)) }
        return LoadedGroup(
            conversationFile = conversationFile,
            files = files,
            changes = if (unsent == null) inFile else inFile + unsent,
            changesFile = changesFile?.takeIf { it.isOurs(me) },
            inTheWay = changesFile?.takeUnless { it.isOurs(me) },
            inFile = inFile,
            hasRealAdmins = files?.knowsAdmins == true && !(adminFile ?: conversationFile).isStandIn(),
        )
    }

    internal suspend fun waiting(): Set<Uuid> {
        val stored = dbm.keyValue.selectByKey(WAITING_GROUPS_KEY)?.data_ ?: return emptySet()
        return stored.decodeToString().split(',').mapNotNullTo(mutableSetOf(), Uuid::parseOrNull)
    }

    internal suspend fun saveWaiting(waiting: Set<Uuid>) {
        if (waiting.isEmpty()) dbm.keyValue.deleteByKey(WAITING_GROUPS_KEY)
        else dbm.keyValue.upsertValue(WAITING_GROUPS_KEY, waiting.joinToString(",").encodeToByteArray())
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

internal fun HomebaseFile.isTaggedGroup() = ChatProtocol.ConversationGroupTag in fileMetadata.appData.tags.orEmpty()

/** The conversation a group changes file is about. */
internal fun HomebaseFile.changedConversationId(): Uuid? = fileMetadata.appData.tags?.singleOrNull()
