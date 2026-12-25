package id.homebase.chat.services.convo

import co.touchlab.kermit.Logger
import id.homebase.api.chat.GroupBase
import id.homebase.api.chat.GroupChanges
import id.homebase.api.chat.GroupState
import id.homebase.api.chat.GroupView
import id.homebase.api.chat.groupChangesOf
import id.homebase.api.chat.groupChangesUniqueId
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

/** A group's changes with the admins its admin file names, null without one: together with its conversation file, the group. */
class ChangedGroup(val changes: GroupChanges, val adminFile: Set<OdinId>?) {
    fun on(conversationFile: HomebaseFile?, me: OdinId): GroupView = changes.on(groupBase(conversationFile, adminFile, me), me)
}

/** Null when there's nothing to go by: no conversation file, or only a stand-in we made for one that's missing. */
internal fun groupBase(conversationFile: HomebaseFile?, adminFile: Set<OdinId>?, me: OdinId): GroupBase? {
    val metadata = conversationFile?.fileMetadata ?: return null
    val isStandIn = conversationFile.isLocalOnlyPlaceholder &&
        ChatProtocol.isPendingSendTag !in metadata.localAppData?.tags.orEmpty()
    if (isStandIn && adminFile.isNullOrEmpty()) return null
    val content = metadata.appData.content?.takeIf { it.isNotEmpty() } ?: return null
    val group = runCatching { OdinSystemSerializer.deserialize<ConversationAppDataJson>(content) }.getOrNull() ?: return null
    val creator = metadata.originalAuthor ?: metadata.senderOdinId ?: me
    val named = adminFile.orEmpty().ifEmpty { group.adminData?.admins.orEmpty().toSet() }
    return GroupBase(
        state = GroupState(group.title.orEmpty(), group.recipients.filterNotNull().toSet(), named.ifEmpty { setOf(creator) }),
        creator = creator,
        knowsAdmins = named.isNotEmpty(),
    )
}

class GroupChangesReader(private val credentialsManager: CredentialsManager, private val dbm: DatabaseManager) {
    private val chatDrive = chatTargetDrive.alias

    /** Null for a group nothing has changed in. */
    suspend fun changedGroup(conversationId: Uuid): ChangedGroup? = changedGroups(listOf(conversationId))[conversationId]

    /** Only the ones something has changed in. */
    suspend fun changedGroups(conversationIds: Collection<Uuid>): Map<Uuid, ChangedGroup> {
        if (conversationIds.isEmpty()) return emptyMap()
        val credentials = credentialsManager.requireActiveCredentials()
        val conversations = conversationIds.associateBy { groupChangesUniqueId(it) }
        val files = dbm.driveMainIndex.selectHomebaseFilesByUniqueIds(credentials.getIdentityId(), chatDrive, conversations.keys)
        val inFiles = files.mapNotNull { file ->
            val conversationId = conversations[file.fileMetadata.appData.uniqueId] ?: return@mapNotNull null
            changesIn(file, credentials.domain)?.let { conversationId to it }
        }.toMap()
        val unsent = unsent().filterKeys { it in conversationIds }
        val changed = (inFiles.keys + unsent.keys).associateWith { (inFiles[it] ?: GroupChanges()) + (unsent[it] ?: GroupChanges()) }
            .filterValues { !it.isEmpty }
        val admins = ConversationAdminInfo.queryBatchFromDb(credentialsManager, dbm, chatDrive, changed.keys)
        return changed.mapValues { (id, changes) -> ChangedGroup(changes, admins[id]) }
    }

    internal suspend fun file(conversationId: Uuid): HomebaseFile? = dbm.driveMainIndex.selectHomebaseFileByUnique(
        credentialsManager.requireActiveCredentials().getIdentityId(), chatDrive, groupChangesUniqueId(conversationId),
    )

    internal suspend fun unsent(): Map<Uuid, GroupChanges> {
        val stored = dbm.keyValue.selectByKey(UNSENT_GROUP_CHANGES_KEY)?.data_ ?: return emptyMap()
        val me = credentialsManager.requireActiveDomain()
        return try {
            OdinSystemSerializer.deserialize<Map<String, String>>(stored.decodeToString())
                .entries.associate { (id, content) -> Uuid.parse(id) to groupChangesOf(content, me) }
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
internal fun changesIn(file: HomebaseFile, me: OdinId): GroupChanges? {
    val content = file.fileMetadata.appData.content?.takeIf { it.isNotEmpty() && !file.isSoftDeleted() } ?: return null
    return try {
        groupChangesOf(content, me)
    } catch (e: Exception) {
        Logger.w(tag = "GroupChanges", throwable = e) { "unreadable group changes file ${file.fileId}" }
        null
    }
}
