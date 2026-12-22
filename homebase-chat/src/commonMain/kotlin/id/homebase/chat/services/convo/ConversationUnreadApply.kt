package id.homebase.chat.services.convo

import co.touchlab.kermit.Logger
import id.homebase.chat.data.ConversationUiModel
import kotlin.time.Instant
import kotlin.uuid.Uuid

internal fun ConversationUiModel.withUnreadCount(count: Int): ConversationUiModel =
    copy(unreadCount = count, unreadMentionCount = if (count == 0) 0 else unreadMentionCount)

/** A conversation whose lastRead moved since [lastReadAtQuery] was taken keeps its own counts. */
internal fun applyUnreadCounts(
    items: List<ConversationUiModel>,
    lastReadAtQuery: Map<Uuid, Instant>,
    unreadMap: Map<Uuid, Int>,
    mentionMap: Map<Uuid, Int>,
    trigger: String,
): List<ConversationUiModel> = items.map { convo ->
    val countedAt = lastReadAtQuery[convo.id]
    if (countedAt != convo.lastRead) {
        if (countedAt != null) {
            Logger.d("ConversationStream: unreadSync skipped convo=${convo.id} lastRead moved during recount")
        }
        return@map convo
    }
    val newCount = unreadMap[convo.id] ?: 0
    // rowAbsent tells a row the SQL filter dropped from one whose lastReadTime is past the message.
    if (convo.unreadCount > 0 && newCount == 0) {
        val rowAbsent = !unreadMap.containsKey(convo.id)
        Logger.w(tag = "UnreadDiag") {
            "badge-disappeared convo=${convo.id} oldCount=${convo.unreadCount} " +
                "newCount=0 rowAbsentFromSqlMap=$rowAbsent " +
                "lastReadMs=${convo.lastRead.toEpochMilliseconds()} " +
                "latestMessageMs=${convo.latestMessageTimestamp.toEpochMilliseconds()} " +
                "dirty=${convo.dirty} trigger=$trigger"
        }
    }
    val newMentions = if (convo.isGroup && newCount > 0) mentionMap[convo.id] ?: 0 else 0
    if (newCount != convo.unreadCount || newMentions != convo.unreadMentionCount) {
        Logger.d("ConversationStream: unreadSync convo=${convo.id} ${convo.unreadCount}->${newCount} mentions=${newMentions}")
        convo.copy(unreadCount = newCount, unreadMentionCount = newMentions)
    } else {
        convo
    }
}
