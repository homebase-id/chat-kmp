package id.homebase.chat.services.convo

import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import kotlin.uuid.Uuid

/** Left stays when a server's answer lacks the tag. Only an old-style group then still has us as a member. */
private fun ConversationUiModel.keepingLeft(prior: ConversationUiModel?): ConversationUiModel {
    val lacksTheTag = conversationState == ConversationState.Removed || isLegacyGroup && !conversationState.isPlaceholder
    return if (prior?.conversationState != ConversationState.Left || !lacksTheTag) this
    else copy(conversationState = ConversationState.Left, exitedAt = exitedAt ?: prior.exitedAt)
}

/**
 * Pure merge of a conversation-FILE refresh ([incoming]) into the current
 * in-memory model ([existing]).
 *
 * The caller puts the result in the list; everything that decides the *values* lives here.
 *
 * ## Message-preview ownership
 *
 * The newest message on this device (`newestMessage`) and the `latestMessageTimestamp` sort key are **owned exclusively
 * by the message pipeline** — [applyIncomingMessageBump] (live arrivals) and [ConversationMapper.applyLastMessage]
 * (cold-load / WS-batch enrichment): a conversation FILE is mapped with neither, so this merge leaves both on their
 * `existing` values. What the file says of its last message (`storedPreview`) is the file's own, and comes from
 * `incoming`; which of the two shows is [ConversationUiModel.lastMessage]'s to say, never by the row's time.
 */
internal fun mergeConversationFileUpdate(
    existing: ConversationUiModel,
    incoming: ConversationUiModel,
): ConversationUiModel {
    val isNowDeleted = incoming.conversationState == ConversationState.Deleted && existing.conversationState != ConversationState.Deleted
    val file = incoming.keepingLeft(existing)

    // Carries the conversation file's localAppData.lastReadTime forward — a peer
    // device's mark-as-read (or our own pushed advance echoing back) advances it
    // and syncs it. lastRead = max keeps it monotonic against a stale echo; dirty
    // (we still owe a server push) is retired once the remote read reaches our
    // local value — see reconciledWithRemoteLastRead. Must override dirty
    // explicitly: the existing.copy base would otherwise preserve a now-stale flag.
    val reconciled = existing.reconciledWithRemoteLastRead(incoming.lastRead)

    // Structural fields (membership, identity) always come from the conversation
    // file, regardless of timestamp. The in-memory timestamp is driven by message
    // arrivals and is almost always newer than metadata.created, so a timestamp
    // guard would silently drop participant/admin/name changes distributed by
    // peers (e.g. leave, add member).
    return existing.copy(
        // What was deleted stays deleted, also once a later message has brought the chat back.
        newestMessage = existing.newestMessage.takeUnless { isNowDeleted },
        unreadCount = if (isNowDeleted) 0 else existing.unreadCount,
        name = incoming.name,
        isGroup = incoming.isGroup,
        isLegacyGroup = incoming.isLegacyGroup,
        admins = incoming.admins,
        avatarModel = incoming.avatarModel,
        avatarTiny = incoming.avatarTiny,
        avatarInitials = incoming.avatarInitials,
        participants = incoming.participants,
        isPinned = incoming.isPinned,
        copiesMomentsToPhotos = incoming.copiesMomentsToPhotos,
        // The draft rides the conversation file's localAppData, so the fresh file
        // owns it — carry it from `incoming` or a live edit / clear on another
        // device (or this one) wouldn't update the list row. #1122.
        draft = incoming.draft,
        momentsSeenUpTo = listOfNotNull(existing.momentsSeenUpTo, incoming.momentsSeenUpTo).maxOrNull(),
        conversationState = file.conversationState,
        exitedAt = file.exitedAt,
        deletedAt = incoming.deletedAt,
        fileUpdated = incoming.fileUpdated,
        lastRead = reconciled.lastRead,
        storedPreview = existing.storedPreviewAfter(incoming),
        previewDue = existing.previewDue || incoming.previewDue,
        hasHadMessages = existing.hasHadMessages || incoming.hasHadMessages,
        dirty = reconciled.dirty,
    )
}

/**
 * Result of reconciling one disk row from a full reload against its prior in-memory row.
 *
 * @property merged            the reconciled conversation model.
 * @property remoteLastReadAdvanced true when the disk row carried a lastRead ahead of ours
 *                           (a peer-device read echo pulled by DriveSync). The caller owns
 *                           the side effect — marking the row unread-dirty so the recount
 *                           corrects it; the pure merge only reports it.
 */
internal data class ConversationReloadMergeResult(
    val merged: ConversationUiModel,
    val remoteLastReadAdvanced: Boolean,
)

/**
 * Pure merge of one freshly mapped disk row ([disk], straight out of
 * [ConversationMapper.mapToBasic]) against the [prior] in-memory row it replaces during a
 * full reload ([ConversationStream.loadBasicConversations]).
 *
 * Enforces the same ownership rule as [mergeConversationFileUpdate], on the other path that
 * produces basic rows: `mapToBasic` has no message, only what the file kept of the last one,
 * so a wholesale replace blanks or ages every resolved snippet until `enrichWithLastMessages` re-runs its JOIN (115-343ms on
 * a Redmi Note 5 Pro), which is the list-wide snippet flash on app open. Derived state that
 * only lives in memory (`unreadCount`, an un-flushed lastRead advance and its owe-push
 * `dirty`) is carried across for the same reason.
 *
 * Deleted/Invalid placeholders carry nothing: they are not the same conversation any more,
 * and `enrichWithLastMessages` has no message row to correct a stale preview with.
 */
internal fun mergeReloadedConversationRow(
    disk: ConversationUiModel,
    prior: ConversationUiModel?,
): ConversationReloadMergeResult {
    if (prior == null) return ConversationReloadMergeResult(disk, remoteLastReadAdvanced = false)
    // The reload read the file before the server's answer to the deletion was in it, or before the chat was back.
    if (ConversationState.Deleted in listOf(prior.conversationState, disk.conversationState) && prior.fileUpdated > disk.fileUpdated) {
        return ConversationReloadMergeResult(prior, remoteLastReadAdvanced = false)
    }

    val reconciled = prior.reconciledWithRemoteLastRead(disk.lastRead)
    val withLocalState = disk.copy(
        lastRead = reconciled.lastRead,
        dirty = reconciled.dirty,
        unreadCount = prior.unreadCount,
        unreadMentionCount = prior.unreadMentionCount,
        momentsSeenUpTo = listOfNotNull(prior.momentsSeenUpTo, disk.momentsSeenUpTo).maxOrNull(),
    )

    val merged = if (disk.conversationState.isPlaceholder) {
        withLocalState
    } else {
        withLocalState.copy(
            newestMessage = prior.newestMessage,
            storedPreview = prior.storedPreviewAfter(disk),
            previewDue = prior.previewDue,
            hasHadMessages = prior.hasHadMessages || disk.hasHadMessages,
            latestMessageTimestamp = maxOf(
                disk.latestMessageTimestamp,
                prior.latestMessageTimestamp,
            ),
        )
    }

    return ConversationReloadMergeResult(
        merged = merged,
        remoteLastReadAdvanced = reconciled.lastRead != prior.lastRead,
    )
}

/**
 * The rows [now], with the last messages that a load begun at [before] put in [loaded]. What a row got meanwhile stays.
 * A preview due in [loaded] is one the load itself made due: what was due before it may be written by now.
 */
internal fun withLoadedLastMessages(
    now: List<ConversationUiModel>,
    before: List<ConversationUiModel>,
    loaded: List<ConversationUiModel>,
): List<ConversationUiModel> {
    val rowsBefore = before.associateBy { it.id }
    val rowsLoaded = loaded.associateBy { it.id }
    return now.map { row ->
        val was = rowsBefore[row.id] ?: return@map row
        // Loaded under another exitedAt; the change of it loads again.
        if (row.exitedAt != was.exitedAt) return@map row
        val new = rowsLoaded.getValue(row.id)
        val here = row.newestMessage
        val hasHeard = here != was.newestMessage && (here == null || new.newestMessage == null || here.at >= new.newestMessage.at)
        row.copy(
            newestMessage = if (hasHeard) here else new.newestMessage,
            storedPreview = if (row.storedPreview != was.storedPreview) row.storedPreview else new.storedPreview,
            previewDue = row.previewDue || new.previewDue,
            latestMessageTimestamp = if (row.latestMessageTimestamp != was.latestMessageTimestamp) maxOf(row.latestMessageTimestamp, new.latestMessageTimestamp)
            else new.latestMessageTimestamp,
            conversationState = if (row.conversationState != was.conversationState) row.conversationState else new.conversationState,
            archivedAt = if (row.archivedAt != was.archivedAt) row.archivedAt else new.archivedAt,
        )
    }
}

internal class ReloadedRows(
    val items: List<ConversationUiModel>,
    val remoteLastReadAdvancedIds: List<Uuid>,
)

/**
 * A full reload's [disk] rows reconciled against the [current] in-memory list, in [disk] order.
 * Left stays, see [keepingLeft]; the rest is [mergeReloadedConversationRow].
 */
internal fun reloadedRows(current: List<ConversationUiModel>, disk: List<ConversationUiModel>): ReloadedRows {
    val priorById = current.associateBy { it.id }
    val advanced = mutableListOf<Uuid>()
    val items = disk.map { row ->
        val prior = priorById[row.id]
        val reload = mergeReloadedConversationRow(row.keepingLeft(prior), prior)
        if (reload.remoteLastReadAdvanced) advanced += row.id
        reload.merged
    }
    return ReloadedRows(items, advanced)
}

/** Appends [conversation] unless its id is already listed; a keyed LazyColumn crashes on a duplicate id. */
internal fun ConversationsData.withInserted(conversation: ConversationUiModel): ConversationsData =
    if (items.any { it.id == conversation.id }) this else copy(items = items + conversation)
