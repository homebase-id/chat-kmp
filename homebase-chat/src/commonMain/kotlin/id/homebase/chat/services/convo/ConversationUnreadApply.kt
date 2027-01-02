package id.homebase.chat.services.convo

import co.touchlab.kermit.Logger
import id.homebase.chat.data.ConversationUiModel

internal fun ConversationUiModel.withUnreadCount(count: Int): ConversationUiModel =
    copy(unreadCount = count, unreadMentionCount = if (count == 0) 0 else unreadMentionCount)

internal fun ConversationUiModel.withUnreadCounts(count: Int, mentions: Int): ConversationUiModel =
    copy(unreadCount = count, unreadMentionCount = if (isGroup && count > 0) mentions else 0)

internal fun logCounted(was: ConversationUiModel, now: ConversationUiModel, trigger: String) {
    Logger.d("ConversationStream: unreadSync convo=${now.id} ${was.unreadCount}->${now.unreadCount} mentions=${now.unreadMentionCount}")
    if (was.unreadCount > 0 && now.unreadCount == 0) Logger.w(tag = "UnreadDiag") {
        "badge-disappeared convo=${now.id} oldCount=${was.unreadCount} newCount=0 " +
            "lastReadMs=${now.lastRead.toEpochMilliseconds()} " +
            "latestMessageMs=${now.latestMessageTimestamp.toEpochMilliseconds()} " +
            "dirty=${now.dirty} trigger=$trigger"
    }
}

/** Nothing changed that a count goes by since the row [was] so; false for one that wasn't there. */
internal fun ConversationUiModel.isAsCounted(was: ConversationUiModel?): Boolean =
    lastRead == was?.lastRead && latestMessageTimestamp == was.latestMessageTimestamp && unreadCount == was.unreadCount

/** [now] with the unread number [counted] on it as it [was], and on top what came since. One read or counted since keeps its own. */
internal fun withCounted(was: ConversationUiModel, now: ConversationUiModel, counted: ConversationUiModel): ConversationUiModel {
    val gotMessages = now.lastRead == was.lastRead && now.latestMessageTimestamp > was.latestMessageTimestamp
    return if (!gotMessages && !now.isAsCounted(was)) now else now.copy(
        unreadCount = counted.unreadCount + (now.unreadCount - was.unreadCount).coerceAtLeast(0),
        unreadMentionCount = counted.unreadMentionCount + (now.unreadMentionCount - was.unreadMentionCount).coerceAtLeast(0),
    )
}
