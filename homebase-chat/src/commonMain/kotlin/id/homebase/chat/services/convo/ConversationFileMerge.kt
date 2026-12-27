package id.homebase.chat.services.convo

import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Result of merging a conversation-FILE refresh into an in-memory model.
 *
 * @property merged          the reconciled conversation model.
 * @property isNewlyRemoved  true when this merge is the first time we observe
 *                           the local identity dropping out of a group. The
 *                           caller owns the side effect (stamp `exitedAt` into
 *                           localAppData + enqueue the outbox push); the pure
 *                           merge only reports it.
 */
internal data class ConversationFileMergeResult(
    val merged: ConversationUiModel,
    val isNewlyRemoved: Boolean,
)

/**
 * Pure merge of a conversation-FILE refresh ([incoming]) into the current
 * in-memory model ([existing]).
 *
 * Extracted out of [ConversationStream.updateConversation] for the same reason
 * [applyIncomingMessageBump] was: so the reconciliation rules can be unit-tested
 * with no DB, Koin, or coroutines. The caller keeps the side effects (the
 * newly-removed `exitedAt` stamp + outbox push, and writing the result into the
 * StateFlow); everything that decides the *values* lives here.
 *
 * ## Message-preview ownership
 *
 * The newest message on this device (`newestMessage`) and the `latestMessageTimestamp` sort key are **owned exclusively
 * by the message pipeline** — [applyIncomingMessageBump] (live arrivals) and [ConversationMapper.applyLastMessage]
 * (cold-load / WS-batch enrichment): a conversation FILE is mapped with neither, so this merge leaves both on their
 * `existing` values. What the file says of its last message (`storedPreview`) is the file's own, and comes from
 * `incoming`; which of the two shows is [ConversationUiModel.lastMessage]'s to say, never by the row's time.
 *
 * @param now used only for the newly-Removed `exitedAt` stamp; passed in so the
 *            function stays pure (no clock read).
 */
internal fun mergeConversationFileUpdate(
    existing: ConversationUiModel,
    incoming: ConversationUiModel,
    now: Instant,
): ConversationFileMergeResult {
    // Left is sticky — only cleared by an explicit rejoin action, not by outbox
    // responses which may not preserve localAppData tags. RejoinPending is the
    // one exception: it means the server shows us back in participants while we
    // still have the Left tag locally.
    val resolvedState = if (existing.conversationState == ConversationState.Left
        && incoming.conversationState != ConversationState.Left
        && incoming.conversationState != ConversationState.RejoinPending
    ) {
        ConversationState.Left
    } else {
        incoming.conversationState
    }

    // First observed Removed transition — caller stamps lastExitedAt into
    // localAppData so the mapper reads it back on later loads.
    val isNewlyRemoved = resolvedState == ConversationState.Removed
            && existing.conversationState != ConversationState.Removed
            && existing.conversationState != ConversationState.Left

    // Clear exitedAt when active again; preserve on Left/Removed (first stamp wins).
    val resolvedExitedAt = when {
        resolvedState == ConversationState.Active
                || resolvedState == ConversationState.RejoinPending -> null

        isNewlyRemoved -> now
        else -> existing.exitedAt ?: incoming.exitedAt
    }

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
    val merged = existing.copy(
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
        conversationState = resolvedState,
        exitedAt = resolvedExitedAt,
        fileUpdated = incoming.fileUpdated,
        lastRead = reconciled.lastRead,
        storedPreview = existing.storedPreviewAfter(incoming),
        previewDue = existing.previewDue || incoming.previewDue,
        hasHadMessages = existing.hasHadMessages || incoming.hasHadMessages,
        dirty = reconciled.dirty,
    )

    return ConversationFileMergeResult(merged = merged, isNewlyRemoved = isNewlyRemoved)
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

/** The rows [now], with the last messages that a load begun at [before] put in [loaded]. What a row got meanwhile stays. */
internal fun withLoadedLastMessages(
    now: List<ConversationUiModel>,
    before: List<ConversationUiModel>,
    loaded: List<ConversationUiModel>,
): List<ConversationUiModel> {
    if (now === before) return loaded
    val rowsBefore = before.associateBy { it.id }
    val rowsLoaded = loaded.associateBy { it.id }
    return now.map { row ->
        val was = rowsBefore[row.id] ?: return@map row
        val new = rowsLoaded.getValue(row.id)
        if (row === was) return@map new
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
 * Left is sticky until an explicit rejoin; the rest is [mergeReloadedConversationRow].
 */
internal fun reloadedRows(current: List<ConversationUiModel>, disk: List<ConversationUiModel>): ReloadedRows {
    val priorById = current.associateBy { it.id }
    val advanced = mutableListOf<Uuid>()
    val items = disk.map { row ->
        val prior = priorById[row.id]
        val withLeft = if (prior?.conversationState == ConversationState.Left) {
            row.copy(conversationState = ConversationState.Left)
        } else row
        val reload = mergeReloadedConversationRow(withLeft, prior)
        if (reload.remoteLastReadAdvanced) advanced += row.id
        reload.merged
    }
    return ReloadedRows(items, advanced)
}

/** Appends [conversation] unless its id is already listed; a keyed LazyColumn crashes on a duplicate id. */
internal fun ConversationsData.withInserted(conversation: ConversationUiModel): ConversationsData =
    if (items.any { it.id == conversation.id }) this else copy(items = items + conversation)
