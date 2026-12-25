package id.homebase.chat.services.convo

import id.homebase.api.chat.GroupChange
import id.homebase.api.chat.GroupChanges
import id.homebase.api.chat.GroupView
import id.homebase.api.chat.groupChangesUniqueId
import id.homebase.api.chat.toFileContent
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.upload.FileUpdateInstructionSet
import id.homebase.api.client.drives.upload.UpdateFileByUniqueIdRequest
import id.homebase.api.client.drives.upload.UpdateLocale
import id.homebase.api.client.drives.upload.UpdateManifest
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.enqueued
import id.homebase.chat.services.ChatProtocol
import id.homebase.core.config.chatTargetDrive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

private val SCANNED_UNTIL_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000b0105")
private const val SCAN_OVERLAP_MS = 24L * 60 * 60 * 1000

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

    /** The group as it is now, null when nothing has changed in it. */
    suspend fun group(conversationId: Uuid): GroupView? =
        reader.changedGroup(conversationId)?.on(conversationFile(conversationId), credentialsManager.requireActiveDomain())

    /** False while we only have a guess at who runs the group. */
    suspend fun knowsAdmins(conversationId: Uuid): Boolean = group(conversationId)?.counted?.isNotEmpty() == true ||
        groupBase(conversationFile(conversationId), adminsInFile(conversationId), credentialsManager.requireActiveDomain())?.knowsAdmins == true

    /** When a change of our own is sent: now, or right after the newest one we know if our clock is behind. */
    suspend fun nextChangeAt(conversationId: Uuid): UnixTimeUtc = mutex.withLock {
        val known = maxOf(group(conversationId)?.newestAt ?: 0, lastChangeAt)
        lastChangeAt = maxOf(UnixTimeUtc.now().milliseconds, known + 1)
        UnixTimeUtc(lastChangeAt)
    }

    /** Status messages, live or synced, in any order; the groups they changed. */
    suspend fun receive(files: List<HomebaseFile>): Set<Uuid> {
        val me = credentialsManager.requireActiveDomain()
        return files.mapNotNull { it.groupChange(me) }.groupBy({ it.first }, { it.second })
            .filterKeys { conversationFile(it).let { file -> file == null || file.isTaggedGroup() } }
            .filter { (conversationId, changes) -> record(conversationId, changes.toSet()) }.keys
    }

    /**
     * The groups changed by the status messages a sync brought, which come without a word. What our server got since the
     * last time, or since the date they count from; held back a day, so one that syncs late still falls inside.
     */
    suspend fun takeInSynced(): Set<Uuid> {
        val scanStartMs = UnixTimeUtc.now().milliseconds
        val identityId = credentialsManager.requireActiveCredentials().getIdentityId()
        val since = dbm.keyValue.selectByKey(SCANNED_UNTIL_KEY)?.data_?.decodeToString()?.toLongOrNull()
            ?: ChatProtocol.GroupChangesCountFromMs
        val changed = receive(activeStatusMessageFiles(dbm, identityId, chatDrive, UnixTimeUtc(since)))
        settleAll()
        dbm.keyValue.upsertValue(SCANNED_UNTIL_KEY, (scanStartMs - SCAN_OVERLAP_MS).toString().encodeToByteArray())
        return changed
    }

    /** True when that changes what we hold. */
    suspend fun record(conversationId: Uuid, changes: Set<GroupChange>): Boolean = mutex.withLock {
        val me = credentialsManager.requireActiveDomain()
        val known = reader.changedGroup(conversationId)?.changes ?: GroupChanges()
        val base = groupBase(conversationFile(conversationId), adminsInFile(conversationId), me)
        val all = known.recorded(changes, base, me).fitted(base, me)
        if (all.changes == known.changes) return@withLock false
        save(conversationId, all, me)
        true
    }

    /** Sends what the group's file lacks of what this device holds; true when the file brought something new. */
    suspend fun settle(conversationId: Uuid): Boolean = mutex.withLock { settleLocked(conversationId) }

    /** After a sync: our copies of the files are the newest, so whatever is still missing in them is sent again. */
    private suspend fun settleAll() = mutex.withLock {
        for (conversationId in reader.unsent().keys) {
            if (dbm.outbox.selectByDriveAndUnique(chatDrive, groupChangesUniqueId(conversationId)) != null) continue
            sent -= groupChangesUniqueId(conversationId)
            settleLocked(conversationId)
        }
    }

    /** The outbox is done with [uniqueId], saved or dropped; what was recorded meanwhile may still have to go. */
    suspend fun onOutboxDone(uniqueId: Uuid) {
        val conversationId = mutex.withLock { sent[uniqueId]?.conversationId } ?: return
        settle(conversationId)
    }

    private suspend fun settleLocked(conversationId: Uuid): Boolean {
        val me = credentialsManager.requireActiveDomain()
        val all = reader.changedGroup(conversationId)?.changes ?: return false
        val base = groupBase(conversationFile(conversationId), adminsInFile(conversationId), me)
        save(conversationId, all.recorded(emptySet(), base, me).fitted(base, me), me)
        return true
    }

    private suspend fun save(conversationId: Uuid, all: GroupChanges, me: OdinId) {
        val file = reader.file(conversationId)
        val inFile = file?.let { changesIn(it, me) } ?: GroupChanges()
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
        val sending = Sent(conversationId, me, version, content)
        if (sent[uniqueId] == sending) return
        val queued = if (file == null) {
            val keyHeader = KeyHeader.newRandom16()
            outboxSync.replaceEnqueue(
                UploadFileRequest(
                    driveId = chatDrive,
                    keyHeader = keyHeader,
                    metadata = metadata(conversationId, uniqueId, content, versionTag = null).encryptContent(keyHeader),
                    // Another device was first: its file is merged when it arrives, not written over.
                    existingFileIsSuccess = true,
                ),
            )
        } else {
            val keyHeader = KeyHeader(iv = ByteArrayUtil.getRndByteArray(16), aesKey = file.keyHeader.aesKey)
            outboxSync.replaceEnqueue(
                UpdateFileByUniqueIdRequest(
                    driveId = chatDrive,
                    uniqueId = uniqueId,
                    keyHeader = keyHeader,
                    instructions = FileUpdateInstructionSet(
                        transferIv = ByteArrayUtil.getRndByteArray(16),
                        locale = UpdateLocale.Local,
                        recipients = emptyList(),
                        manifest = UpdateManifest.build(
                            payloads = null, toDeletePayloads = null, thumbnails = null, generatePayloadIv = false,
                        ),
                    ),
                    metadata = metadata(conversationId, uniqueId, content, version).encryptContent(keyHeader),
                ),
            )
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

    private suspend fun adminsInFile(conversationId: Uuid) =
        ConversationAdminInfo.queryFromDb(credentialsManager, dbm, chatDrive, conversationId)

    private suspend fun conversationFile(conversationId: Uuid): HomebaseFile? = dbm.driveMainIndex.selectHomebaseFileByUnique(
        credentialsManager.requireActiveCredentials().getIdentityId(), chatDrive, conversationId,
    )
}

internal fun HomebaseFile.isTaggedGroup() = ChatProtocol.ConversationGroupTag in fileMetadata.appData.tags.orEmpty()

/** The conversation a group changes file is about. */
internal fun HomebaseFile.changedConversationId(): Uuid? = fileMetadata.appData.tags?.singleOrNull()
