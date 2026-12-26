package id.homebase.chat.services.convo

import co.touchlab.kermit.Logger
import id.homebase.api.HomebaseProtocol
import id.homebase.api.chat.GroupChange
import id.homebase.api.chat.GroupState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.QueryBatch
import id.homebase.api.sync.database.QueryBatchResult
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.GroupHealInfo
import id.homebase.chat.services.StatusMessage
import id.homebase.chat.services.StatusMessageData
import kotlin.uuid.Uuid

private const val STATUS_SCAN_PAGE_SIZE = 500
private const val STATUS_SCAN_OVERLAP_MS = 24L * 60 * 60 * 1000

/** What a status message says; null for any other file, or one that can't be read. */
internal fun HomebaseFile.statusMessage(): StatusMessageData? {
    val appData = fileMetadata.appData
    if (appData.dataType != ChatProtocol.ChatStatusMessageDataType) return null
    return appData.content?.let { runCatching { OdinSystemSerializer.deserialize<StatusMessageData>(it) }.getOrNull() }
}

/** The group change a status message tells, and the conversation it was sent in; null for any other file. */
internal fun HomebaseFile.groupChange(me: OdinId): Pair<Uuid, GroupChange>? {
    if (isSoftDeleted()) return null
    // Our own, not sent yet: who sent it recorded it already, and may still take it back.
    if (ChatProtocol.isPendingSendTag in fileMetadata.localAppData?.tags.orEmpty()) return null
    val conversationId = fileMetadata.appData.groupId ?: return null
    val at = sqlUserDateMs().takeIf { it >= ChatProtocol.GroupChangesCountFromMs } ?: return null
    // Our server sets it from the connection; originalAuthor is only what the sending server says. Ours are from our own devices.
    return statusMessage()?.groupChange(conversationId, at, by = fileMetadata.senderOdinId ?: me, me)?.let { conversationId to it }
}

/** The change this tells of, sent in [conversationId], as [me] reads it; null when it tells of none. */
internal fun StatusMessageData.groupChange(conversationId: Uuid, at: Long, by: OdinId, me: OdinId): GroupChange? {
    val group = groupHeal
    if (group != null && group.conversationUniqueId != conversationId) return null
    return when (statusMessage) {
        StatusMessage.ConversationTitleUpdated -> GroupChange.Renamed(at, by, title)
        StatusMessage.ConversationMemberAdded -> subject?.let { GroupChange.Added(at, by, it, group?.takeIf { subject == me }?.toGroupState()) }
        StatusMessage.ConversationMemberRemoved -> subject?.let { GroupChange.Removed(at, by, it, subjectWasAdmin == true) }
        StatusMessage.ConversationMemberLeft, StatusMessage.ConversationMemberDeclinedRejoin -> if (subject == by) GroupChange.Left(at, by) else null
        StatusMessage.ConversationAdminAdded -> subject?.let { GroupChange.AdminAdded(at, by, it) }
        StatusMessage.ConversationAdminRemoved -> subject?.let { GroupChange.AdminRemoved(at, by, it) }
        StatusMessage.GroupHealRequested -> group?.toGroupState()?.let { GroupChange.Healed(at, by, it) }
        else -> null
    }
}

/** Null without an admin in it: older apps didn't always say who they are. */
private fun GroupHealInfo.toGroupState(): GroupState? {
    val members = canonicalParticipants.toSet()
    val admins = canonicalAdmins.orEmpty().toSet().intersect(members)
    return GroupState(canonicalTitle, members, admins).takeIf { admins.isNotEmpty() }
}

/** Whether it can be sent: it rides in the message's header. */
internal fun StatusMessageData.fitsOneMessage(): Boolean = HomebaseProtocol.fitsHeaderContent(OdinSystemSerializer.serialize(this))

/** In the order given, so a designation followed by a revocation ends revoked. */
internal suspend fun dispatchStatusMessages(
    messageFiles: List<HomebaseFile>,
    onHealRequested: (suspend (status: StatusMessageData, sender: OdinId, messageFile: HomebaseFile) -> Unit)?,
    onDesignated: (suspend (sender: OdinId, messageFile: HomebaseFile) -> Unit)?,
    onRevoked: (suspend (sender: OdinId, messageFile: HomebaseFile) -> Unit)?,
) {
    for (file in messageFiles) {
        val status = file.statusMessage() ?: continue
        // Null on our own synced copy, so this only fires on the receiver side.
        val sender = file.fileMetadata.originalAuthor ?: file.fileMetadata.senderOdinId ?: continue
        try {
            when (status.statusMessage) {
                // Whom our own server got it from: the sender above can be originalAuthor, which nobody checks.
                StatusMessage.GroupHealRequested -> file.fileMetadata.senderOdinId?.let { onHealRequested?.invoke(status, it, file) }
                StatusMessage.EmergencyContactDesignated -> onDesignated?.invoke(sender, file)
                StatusMessage.EmergencyContactRevoked -> onRevoked?.invoke(sender, file)
                else -> Unit
            }
        } catch (e: Exception) {
            Logger.e(e) {
                "ConversationStream: ${status.statusMessage} handler threw for sender=${sender.domainName}: ${e.message}"
            }
        }
    }
}

/**
 * Hands [handle] the status messages our server got since the last time it was through with them, or since [atFirst]; held
 * back a day, so one that syncs late still falls inside. Unless [isAll], the next time starts where this one did: a sync
 * that stopped halfway leaves some behind.
 */
internal suspend fun <T> scanSyncedStatusMessages(
    dbm: DatabaseManager,
    identityId: Uuid,
    driveId: Uuid,
    positionKey: Uuid,
    atFirst: UnixTimeUtc?,
    isAll: Boolean,
    handle: suspend (List<HomebaseFile>) -> T,
): T {
    val startedAt = UnixTimeUtc.now().milliseconds
    val since = dbm.keyValue.selectByKey(positionKey)?.data_?.decodeToString()?.toLongOrNull()?.let(::UnixTimeUtc) ?: atFirst
    val result = handle(activeStatusMessageFiles(dbm, identityId, driveId, since))
    if (isAll) dbm.keyValue.upsertValue(positionKey, (startedAt - STATUS_SCAN_OVERLAP_MS).toString().encodeToByteArray())
    return result
}

/** Status messages not yet consumed (soft-deleted), created after [createdAfter] when given, oldest first. */
internal suspend fun activeStatusMessageFiles(
    dbm: DatabaseManager,
    identityId: Uuid,
    driveId: Uuid,
    createdAfter: UnixTimeUtc? = null,
): List<HomebaseFile> = allPages(createdAfter) { cursor ->
    QueryBatch(identityId).queryBatchAsync(
        dbm = dbm,
        driveId = driveId,
        noOfItems = STATUS_SCAN_PAGE_SIZE,
        cursor = cursor,
        sortOrder = QueryBatchSortOrder.OldestFirst,
        sortField = QueryBatchSortField.CreatedDate,
        fileSystemType = 0,
        datatypesAnyOf = listOf(ChatProtocol.ChatStatusMessageDataType),
    )
}

/** The ones sent in one conversation after [sentAfter]. Sorted by when they were sent, for the per-conversation index. */
internal suspend fun statusMessagesIn(
    dbm: DatabaseManager,
    identityId: Uuid,
    driveId: Uuid,
    conversationId: Uuid,
    sentAfter: UnixTimeUtc,
): List<HomebaseFile> = allPages(sentAfter) { cursor ->
    QueryBatch(identityId).queryBatchAsync(
        dbm = dbm,
        driveId = driveId,
        noOfItems = STATUS_SCAN_PAGE_SIZE,
        cursor = cursor,
        sortOrder = QueryBatchSortOrder.OldestFirst,
        sortField = QueryBatchSortField.UserDate,
        fileSystemType = 0,
        filetypesAnyOf = listOf(ChatProtocol.MessageFileType),
        datatypesAnyOf = listOf(ChatProtocol.ChatStatusMessageDataType),
        groupIdAnyOf = listOf(conversationId),
    )
}

private suspend fun allPages(start: UnixTimeUtc?, query: suspend (QueryBatchCursor?) -> QueryBatchResult): List<HomebaseFile> {
    val files = mutableListOf<HomebaseFile>()
    var cursor = start?.let(QueryBatchCursor::fromStartPoint)
    do {
        val page = query(cursor)
        files += page.records
        cursor = page.cursor
    } while (page.hasMoreRows && page.records.isNotEmpty())
    return files
}
