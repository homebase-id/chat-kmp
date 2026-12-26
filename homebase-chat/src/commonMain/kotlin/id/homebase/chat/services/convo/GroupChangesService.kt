package id.homebase.chat.services.convo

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
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.enqueued
import id.homebase.chat.services.ChatProtocol
import id.homebase.core.config.chatTargetDrive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

private val SCANNED_UNTIL_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000b0105")

/**
 * Keeps what changed in our groups on top of their files, in one file of our own per group ([GroupChanges]): the group's
 * own files are the creator's, and once we change our copy our server drops the creator's next version.
 *
 * A change is on this device until our server has it in the file. Another device saving in between makes our save a
 * version mismatch, which the outbox drops; when that device's file arrives, [settle] sends the two together, once per
 * version.
 */
class GroupChangesService(
    private val credentialsManager: CredentialsManager,
    private val dbm: DatabaseManager,
    private val outboxSync: OutboxSync,
) {
    private val chatDrive = chatTargetDrive.alias
    private val reader = GroupChangesReader(credentialsManager, dbm)
    private val mutex = Mutex()

    /** What we last sent of each file, and on which version of it, by its uniqueId. */
    private data class Sent(val conversationId: Uuid, val me: OdinId, val version: Uuid?, val content: String)

    private val sent = mutableMapOf<Uuid, Sent>()
    private var lastChangeAt = 0L

    suspend fun knowsAdmins(conversationId: Uuid): Boolean = reader.load(conversationId).knowsAdmins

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
        return files.mapNotNull { it.groupChange(me) }.groupBy({ it.first }, { it.second })
            .filter { (conversationId, changes) -> takeIn(conversationId, changes) }.keys
    }

    /** The groups changed by the status messages a sync brought, which come without a word. */
    suspend fun takeInSynced(): Set<Uuid> = scanSyncedStatusMessages(
        dbm = dbm,
        identityId = credentialsManager.requireActiveCredentials().getIdentityId(),
        driveId = chatDrive,
        positionKey = SCANNED_UNTIL_KEY,
        atFirst = UnixTimeUtc(ChatProtocol.GroupChangesCountFromMs),
    ) { files -> receive(files).also { settleAll() } }

    /** [changes] to one group, heard or our own; true when that changes what we have. */
    suspend fun takeIn(conversationId: Uuid, changes: List<GroupChange>): Boolean = mutex.withLock {
        val group = reader.load(conversationId)
        val all = group.with(changes, conversationId)
        if (all == group.changes) return@withLock false
        save(conversationId, group, all)
        true
    }

    /** One of a group's files arrived: who is an admin may be news, and it may lack what this device holds. */
    suspend fun settle(conversationId: Uuid) = mutex.withLock {
        val group = reader.load(conversationId)
        save(conversationId, group, group.with(heard(conversationId), conversationId))
    }

    /** After a sync: our copies of the files are the newest, so whatever is still missing in them is sent again. */
    private suspend fun settleAll() = mutex.withLock {
        for (conversationId in reader.unsent().keys) {
            if (dbm.outbox.selectByDriveAndUnique(chatDrive, groupChangesUniqueId(conversationId)) != null) continue
            sent -= groupChangesUniqueId(conversationId)
            sendAgain(conversationId)
        }
    }

    /** The outbox is done with [uniqueId], saved or dropped; what was taken in meanwhile may still have to go. */
    suspend fun onOutboxDone(uniqueId: Uuid) = mutex.withLock { sent[uniqueId]?.let { sendAgain(it.conversationId) } }

    private suspend fun sendAgain(conversationId: Uuid) {
        val group = reader.load(conversationId)
        save(conversationId, group, group.changes.fitted(group.files))
    }

    private suspend fun LoadedGroup.with(new: List<GroupChange>, conversationId: Uuid): GroupChanges {
        // Not an old-style group: it has no admins.
        if (conversationFile?.isTaggedGroup() == false) return changes
        return changes.withAll(new, files, credentialsManager.requireActiveDomain()) { heard(conversationId) }.fitted(files)
    }

    /** Every change this device has a message about, counted or not. */
    private suspend fun heard(conversationId: Uuid): List<GroupChange> {
        val credentials = credentialsManager.requireActiveCredentials()
        val since = UnixTimeUtc(ChatProtocol.GroupChangesCountFromMs)
        return activeStatusMessageFiles(dbm, credentials.getIdentityId(), chatDrive, since, conversationId)
            .mapNotNull { it.groupChange(credentials.domain)?.second }
    }

    private suspend fun save(conversationId: Uuid, group: LoadedGroup, all: GroupChanges) {
        val file = group.changesFile
        val inFile = file?.let(::changesIn) ?: GroupChanges()
        val unsent = reader.unsent()
        val uniqueId = groupChangesUniqueId(conversationId)
        if (inFile + all == inFile || all == inFile) {
            if (conversationId in unsent) reader.saveUnsent(unsent - conversationId)
            sent -= uniqueId
            return
        }
        reader.saveUnsent(unsent + (conversationId to all))

        val content = all.toFileContent()
        val version = file?.fileMetadata?.versionTag
        val sending = Sent(conversationId, credentialsManager.requireActiveDomain(), version, content)
        if (sent[uniqueId] == sending) return
        val keyHeader = file?.keyHeader?.withNewIv() ?: KeyHeader.newRandom16()
        val metadata = metadata(conversationId, uniqueId, content, version).encryptContent(keyHeader)
        val queued = if (file == null) {
            // Another device was first: its file is merged when it arrives, not written over.
            outboxSync.replaceEnqueue(UploadFileRequest(chatDrive, keyHeader, metadata, existingFileIsSuccess = true))
        } else {
            outboxSync.replaceEnqueue(UpdateFileByUniqueIdRequest(chatDrive, uniqueId, keyHeader, headerOnlyUpdate(), metadata))
        }
        // Refused while our first save is still going out: onOutboxDone comes back to it.
        sent[uniqueId] = if (queued.enqueued) sending else sending.copy(content = "")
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
            fileType = ChatProtocol.GroupChangesFileType,
            content = content,
        ),
    )
}

internal fun HomebaseFile.isTaggedGroup() = ChatProtocol.ConversationGroupTag in fileMetadata.appData.tags.orEmpty()

/** The conversation a group changes file is about. */
internal fun HomebaseFile.changedConversationId(): Uuid? = fileMetadata.appData.tags?.singleOrNull()
