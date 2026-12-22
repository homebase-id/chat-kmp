package id.homebase.chat.services.convo

import co.touchlab.kermit.Logger
import id.homebase.chat.data.ConversationUiModel
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Applies the unread counts of a full recount to [items], the list as it is now.
 *
 * [unreadMap] and [mentionMap] were counted against [lastReadAtQuery], each
 * conversation's lastRead when the recount started. A conversation whose
 * lastRead has moved since, or that wasn't in the list then, keeps its own counts.
 */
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
    // Diagnostic for the asymmetric-badge investigation (plan
    // snazzy-frolicking-crown). Fires only when an in-memory unread
    // count is about to be erased to zero — the exact "badge
    // disappeared" symptom the user reported. We distinguish the
    // two hypotheses by whether the convo appears in unreadMap:
    //   - absent  ⇒ H2: the SQL filter excluded the row entirely
    //                   (originalAuthor IS NULL / fileState / dataType).
    //   - present ⇒ H1: the row is counted but lastReadTime is
    //                   saturated past the message.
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
