package id.homebase.chat.services.convo

import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel

/** Left stays when a server's answer lacks the tag. Only an old-style group then still has us as a member. */
private fun ConversationUiModel.keepingLeft(prior: ConversationUiModel): ConversationUiModel {
    val lacksTheTag = conversationState == ConversationState.Removed || isLegacyGroup && !conversationState.isPlaceholder
    return if (prior.conversationState != ConversationState.Left || !lacksTheTag) this
    else copy(conversationState = ConversationState.Left, exitedAt = exitedAt ?: prior.exitedAt)
}

/** The row is of a later file than [file]. A stand-in says it was changed near 0, so its time compares only with another's. */
private fun ConversationUiModel.isNewerThan(file: ConversationUiModel): Boolean =
    isStandIn == file.isStandIn && fileUpdated > file.fileUpdated

/** Nothing but what the messages, the reading and the count put on the row has changed since it [was] so. */
private fun ConversationUiModel.hasFileOf(was: ConversationUiModel): Boolean = this == was.copy(
    newestMessage = newestMessage, storedPreview = storedPreview, previewDue = previewDue, hasHadMessages = hasHadMessages,
    latestMessageTimestamp = latestMessageTimestamp, unreadCount = unreadCount, unreadMentionCount = unreadMentionCount,
    lastRead = lastRead, dirty = dirty, momentsSeenUpTo = momentsSeenUpTo,
)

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
    // Read before the chat was archived or deleted, or before it was back, and must not undo that.
    val away = listOf(ConversationState.Archived, ConversationState.Deleted)
    if (existing.isNewerThan(file) && (existing.conversationState in away || file.conversationState in away)) return existing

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
        isStandIn = incoming.isStandIn,
        lastRead = reconciled.lastRead,
        storedPreview = existing.storedPreviewAfter(incoming),
        previewDue = existing.previewDue || incoming.previewDue,
        hasHadMessages = existing.hasHadMessages || incoming.hasHadMessages,
        dirty = reconciled.dirty,
    )
}

/**
 * [disk], a row that a load mapped from its file, with what only [prior], the row in the list, has: its messages, its
 * unread number and a read still to be sent. One that changed by its file since it [was] so when the load began stays.
 * A deleted or broken one keeps no message, nothing would correct it.
 */
internal fun mergeReloadedConversationRow(
    was: ConversationUiModel,
    prior: ConversationUiModel,
    disk: ConversationUiModel,
): ConversationUiModel {
    val file = disk.keepingLeft(prior)
    // A chat added since the load began is only known to be newer by its time, which a group change leaves as it was.
    if (prior.isNewerThan(file) || prior.fileUpdated >= file.fileUpdated && !prior.hasFileOf(was)) return prior

    val reconciled = prior.reconciledWithRemoteLastRead(disk.lastRead)
    val withLocalState = file.copy(
        lastRead = reconciled.lastRead,
        dirty = reconciled.dirty,
        unreadCount = prior.unreadCount,
        unreadMentionCount = prior.unreadMentionCount,
        momentsSeenUpTo = listOfNotNull(prior.momentsSeenUpTo, disk.momentsSeenUpTo).maxOrNull(),
    )

    return if (disk.conversationState.isPlaceholder) {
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
}

/**
 * [now] with the last message that a load begun at [was] put in [loaded]. What it got meanwhile stays.
 * A preview due in [loaded] is one the load itself made due: what was due before it may be written by now.
 */
internal fun withLoadedLastMessage(was: ConversationUiModel, now: ConversationUiModel, loaded: ConversationUiModel): ConversationUiModel {
    // Loaded under another exitedAt; the change of it loads again.
    if (now.exitedAt != was.exitedAt) return now
    val here = now.newestMessage
    val hasHeard = here != was.newestMessage && (here == null || loaded.newestMessage == null || here.at >= loaded.newestMessage.at)
    return now.copy(
        newestMessage = if (hasHeard) here else loaded.newestMessage,
        storedPreview = if (now.storedPreview != was.storedPreview) now.storedPreview else loaded.storedPreview,
        previewDue = now.previewDue || loaded.previewDue,
        latestMessageTimestamp = if (now.latestMessageTimestamp != was.latestMessageTimestamp) maxOf(now.latestMessageTimestamp, loaded.latestMessageTimestamp)
        else loaded.latestMessageTimestamp,
    )
}

/** Appends [conversation] unless its id is already listed; a keyed LazyColumn crashes on a duplicate id. */
internal fun ConversationsData.withInserted(conversation: ConversationUiModel): ConversationsData =
    if (items.any { it.id == conversation.id }) this else copy(items = items + conversation)
