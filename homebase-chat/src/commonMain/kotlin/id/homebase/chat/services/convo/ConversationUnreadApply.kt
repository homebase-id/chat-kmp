package id.homebase.chat.services.convo

import co.touchlab.kermit.Logger
import id.homebase.chat.data.ConversationUiModel

internal fun ConversationUiModel.withUnreadCount(count: Int): ConversationUiModel =
    copy(unreadCount = count, unreadMentionCount = if (count == 0) 0 else unreadMentionCount)

/** [count] is null when the query has no row for it. */
internal fun ConversationUiModel.withUnreadCounts(count: Int?, mentions: Int?, trigger: String): ConversationUiModel {
    val newCount = count ?: 0
    // rowAbsent tells a row the SQL filter dropped from one whose lastReadTime is past the message.
    if (unreadCount > 0 && newCount == 0) {
        Logger.w(tag = "UnreadDiag") {
            "badge-disappeared convo=$id oldCount=$unreadCount " +
                "newCount=0 rowAbsentFromSqlMap=${count == null} " +
                "lastReadMs=${lastRead.toEpochMilliseconds()} " +
                "latestMessageMs=${latestMessageTimestamp.toEpochMilliseconds()} " +
                "dirty=$dirty trigger=$trigger"
        }
    }
    val newMentions = if (isGroup && newCount > 0) mentions ?: 0 else 0
    if (newCount == unreadCount && newMentions == unreadMentionCount) return this
    Logger.d("ConversationStream: unreadSync convo=$id $unreadCount->$newCount mentions=$newMentions")
    return copy(unreadCount = newCount, unreadMentionCount = newMentions)
}

/** Nothing changed that a count goes by since the row [was] so; false for one that wasn't there. */
internal fun ConversationUiModel.isAsCounted(was: ConversationUiModel?): Boolean =
    lastRead == was?.lastRead && latestMessageTimestamp == was.latestMessageTimestamp && unreadCount == was.unreadCount

/** [now] with the unread number [counted] on it as it [was]; one read or written to since keeps its own. */
internal fun withCounted(was: ConversationUiModel, now: ConversationUiModel, counted: ConversationUiModel): ConversationUiModel =
    if (now.isAsCounted(was)) now.copy(unreadCount = counted.unreadCount, unreadMentionCount = counted.unreadMentionCount) else now
