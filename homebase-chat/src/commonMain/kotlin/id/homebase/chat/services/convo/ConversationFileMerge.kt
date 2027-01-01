package id.homebase.chat.services.convo

import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel

/** Left stays when a server's answer lacks the tag. Only an old-style group then still has us as a member. */
private fun ConversationUiModel.keepingLeft(prior: ConversationUiModel?): ConversationUiModel {
    val lacksTheTag = conversationState == ConversationState.Removed || isLegacyGroup && !conversationState.isPlaceholder
    return if (prior?.conversationState != ConversationState.Left || !lacksTheTag) this
    else copy(conversationState = ConversationState.Left, exitedAt = exitedAt ?: prior.exitedAt)
}

/** [file] was read before the chat was archived or deleted, or before it was back, and must not undo that. */
private fun ConversationUiModel.wasPutAwayOrBackSince(file: ConversationUiModel): Boolean {
    val away = listOf(ConversationState.Archived, ConversationState.Deleted)
    return fileUpdated > file.fileUpdated && (conversationState in away || file.conversationState in away)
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
 * by the message pipeline** — [applyIncomingMessageBump] (live arrivals) and [withLoadedLastMessage] (a load): a
 * conversation FILE is mapped with neither, so this merge leaves both on their `existing` values. What the file says of
 * its last message (`storedPreview`) is the file's own, and comes from `incoming`; which of the two shows is
 * [ConversationUiModel.lastMessage]'s to say, never by the row's time.
 */
internal fun mergeConversationFileUpdate(
    existing: ConversationUiModel,
    incoming: ConversationUiModel,
): ConversationUiModel {
    val file = incoming.keepingLeft(existing)
    if (existing.wasPutAwayOrBackSince(file)) return existing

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
        awaySince = incoming.awaySince,
        fileUpdated = incoming.fileUpdated,
        lastRead = reconciled.lastRead,
        storedPreview = existing.storedPreviewAfter(incoming),
        previewDue = existing.previewDue || incoming.previewDue,
        hasHadMessages = existing.hasHadMessages || incoming.hasHadMessages,
        dirty = reconciled.dirty,
    )
}

/**
 * Pure merge of one freshly mapped disk row ([disk], straight out of
 * [ConversationMapper.mapToBasic]) against the [prior] in-memory row it replaces during a
 * full reload ([ConversationStream.loadBasicConversations]). Another device's read that came
 * with it changes the unread number.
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
    prior: ConversationUiModel,
): MergedRow {
    val file = disk.keepingLeft(prior)
    if (prior.wasPutAwayOrBackSince(file)) return MergedRow(prior)

    val reconciled = prior.reconciledWithRemoteLastRead(disk.lastRead)
    val withLocalState = file.copy(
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

    return MergedRow(merged, countAgain = reconciled.lastRead != prior.lastRead)
}

/**
 * [now] with the last message that a load begun at [was] put in [loaded]. What it got meanwhile stays.
 * A preview due in [loaded] is one the load itself made due: what was due before it may be written by now.
 */
internal fun withLoadedLastMessage(was: ConversationUiModel?, now: ConversationUiModel, loaded: ConversationUiModel): MergedRow {
    // Loaded under another exitedAt; the change of it loads again.
    if (was == null || now.exitedAt != was.exitedAt) return MergedRow(now)
    val here = now.newestMessage
    val hasHeard = here != was.newestMessage && (here == null || loaded.newestMessage == null || here.at >= loaded.newestMessage.at)
    return MergedRow(now.copy(
        newestMessage = if (hasHeard) here else loaded.newestMessage,
        storedPreview = if (now.storedPreview != was.storedPreview) now.storedPreview else loaded.storedPreview,
        previewDue = now.previewDue || loaded.previewDue,
        latestMessageTimestamp = if (now.latestMessageTimestamp != was.latestMessageTimestamp) maxOf(now.latestMessageTimestamp, loaded.latestMessageTimestamp)
        else loaded.latestMessageTimestamp,
    ))
}

/** Appends [conversation] unless its id is already listed; a keyed LazyColumn crashes on a duplicate id. */
internal fun ConversationsData.withInserted(conversation: ConversationUiModel): ConversationsData =
    if (items.any { it.id == conversation.id }) this else copy(items = items + conversation)
