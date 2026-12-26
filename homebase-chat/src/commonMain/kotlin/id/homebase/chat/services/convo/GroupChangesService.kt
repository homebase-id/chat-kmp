package id.homebase.chat.services.convo

import id.homebase.api.chat.GROUP_CHANGES_FILE_TYPE
import id.homebase.api.chat.GroupChange
import id.homebase.api.chat.GroupChanges
import id.homebase.api.chat.groupChangesUniqueId
import id.homebase.api.chat.toFileContent
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.upload.UpdateFileByUniqueIdRequest
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.drives.upload.headerOnlyUpdate
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OutboxSync
import id.homebase.chat.services.ChatProtocol
import id.homebase.core.config.chatTargetDrive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

private val SCANNED_UNTIL_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000b0105")

/**
 * Keeps what changed in our groups in one file of our own per group ([GroupChanges]): the group's own files are the
 * creator's, and once we change our copy our server drops the creator's next version.
 */
class GroupChangesService(
    private val credentialsManager: CredentialsManager,
    private val dbm: DatabaseManager,
    private val outboxSync: OutboxSync,
) {
    private val chatDrive = chatTargetDrive.alias
    private val reader = GroupChangesReader(credentialsManager, dbm)
    private val mutex = Mutex()
    private var lastChangeAt = 0L

    /** False while we only have a guess at who runs the group. */
    suspend fun knowsAdmins(conversationId: Uuid): Boolean = reader.load(conversationId).let { it.changes.knowsAdmins(it.files) }

    /**
     * When our own next change is sent, and [count] - 1 more behind it, a millisecond apart: now, or right after the newest
     * one we know if our clock is behind.
     */
    suspend fun nextChangeAt(conversationId: Uuid, count: Int = 1): UnixTimeUtc = mutex.withLock {
        val first = maxOf(UnixTimeUtc.now().milliseconds, maxOf(reader.load(conversationId).changes.newestAt, lastChangeAt) + 1)
        lastChangeAt = first + count - 1
        UnixTimeUtc(first)
    }

    /** Status messages, live or synced, in any order; the groups they changed. */
    suspend fun receive(files: List<HomebaseFile>): Set<Uuid> {
        val me = credentialsManager.requireActiveDomain()
        return takeIn(files.mapNotNull { it.groupChange(me) }.groupBy({ it.first }, { it.second }))
    }

    /** The groups changed by the status messages a sync brought, which come without a word. */
    suspend fun takeInSynced(): Set<Uuid> = scanSyncedStatusMessages(
        dbm = dbm,
        identityId = credentialsManager.requireActiveCredentials().getIdentityId(),
        driveId = chatDrive,
        positionKey = SCANNED_UNTIL_KEY,
        atFirst = UnixTimeUtc(ChatProtocol.GroupChangesCountFromMs),
    ) { files -> receive(files).also { settle(reader.unsent().keys) } }

    /** Our own [changes] to one group; true when that changes what we have. */
    suspend fun takeIn(conversationId: Uuid, changes: List<GroupChange>): Boolean = takeIn(mapOf(conversationId to changes)).isNotEmpty()

    private suspend fun takeIn(changes: Map<Uuid, List<GroupChange>>): Set<Uuid> = update(changes.keys) { id, group ->
        var heard: List<GroupChange>? = null
        group.with(changes.getValue(id)) { heard ?: allHeard(id).also { heard = it } }
    }

    /** A group's admin file arrived: who may change it may be news, also for what they sent before. */
    suspend fun lookAgain(conversationId: Uuid) {
        val heard = allHeard(conversationId)
        update(setOf(conversationId)) { _, group -> group.with(heard) { heard } }
    }

    /** What another device of ours saved arrived: the two are put together, and what its file lacks is sent. */
    suspend fun settle(conversationIds: Set<Uuid>) {
        update(conversationIds) { _, group -> group.changes.fitted(group.files) }
    }

    /** Null when that changes nothing. */
    private suspend fun LoadedGroup.with(new: List<GroupChange>, heard: suspend () -> List<GroupChange>): GroupChanges? {
        // An old-style group has no admins.
        if (conversationFile?.isTaggedGroup() == false) return null
        return changes.withAll(new, files, credentialsManager.requireActiveDomain(), heard).fitted(files).takeIf { it != changes }
    }

    /** Every change this device has a message about, counted or not. */
    private suspend fun allHeard(conversationId: Uuid): List<GroupChange> {
        val credentials = credentialsManager.requireActiveCredentials()
        return statusMessagesIn(dbm, credentials.getIdentityId(), chatDrive, conversationId, UnixTimeUtc(ChatProtocol.GroupChangesCountFromMs))
            .mapNotNull { it.groupChange(credentials.domain)?.second }
    }

    /** Saves and sends what [change] makes of each group, null for one to leave as it is; the ones it didn't. */
    private suspend fun update(conversationIds: Set<Uuid>, change: suspend (Uuid, LoadedGroup) -> GroupChanges?): Set<Uuid> = mutex.withLock {
        if (conversationIds.isEmpty()) return@withLock emptySet()
        val unsent = reader.unsent()
        val groups = reader.load(conversationIds, unsent)
        val all = groups.mapNotNull { (id, group) -> change(id, group)?.let { id to it } }.toMap()
        val lacking = all.filter { (id, changes) -> groups.getValue(id).inFile.let { it + changes != it } }
        val nowUnsent = unsent - all.keys + lacking
        if (nowUnsent != unsent) reader.saveUnsent(nowUnsent)
        for ((id, changes) in lacking) send(id, groups.getValue(id).changesFile, changes)
        all.keys
    }

    /**
     * Another device saving in between makes this a version mismatch, which the outbox drops: the change stays unsent until
     * that device's file arrives.
     */
    private suspend fun send(conversationId: Uuid, file: HomebaseFile?, changes: GroupChanges) {
        val uniqueId = groupChangesUniqueId(conversationId)
        val keyHeader = file?.keyHeader?.withNewIv() ?: KeyHeader.newRandom16()
        val metadata = metadata(conversationId, uniqueId, changes.toFileContent(), file?.fileMetadata?.versionTag).encryptContent(keyHeader)
        if (file == null) {
            // Another device was first: its file is merged when it arrives, not written over.
            outboxSync.replaceEnqueue(UploadFileRequest(chatDrive, keyHeader, metadata, existingFileIsSuccess = true))
        } else {
            // Our create may still be queued, and the outbox doesn't replace that with an update.
            dbm.outbox.deleteBy(chatDrive, uniqueId)
            outboxSync.replaceEnqueue(UpdateFileByUniqueIdRequest(chatDrive, uniqueId, keyHeader, headerOnlyUpdate(), metadata))
        }
    }

    private fun metadata(conversationId: Uuid, uniqueId: Uuid, content: String, versionTag: Uuid?) = UploadFileMetadata(
        allowDistribution = false,
        isEncrypted = true,
        versionTag = versionTag,
        accessControlList = AccessControlList(requiredSecurityGroup = SecurityGroupType.Owner.value),
        appData = UploadAppFileMetaData(
            uniqueId = uniqueId,
            // Not the groupId: clearing a conversation deletes everything with that.
            tags = listOf(conversationId),
            fileType = GROUP_CHANGES_FILE_TYPE,
            content = content,
        ),
    )
}
