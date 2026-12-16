package id.homebase.chat.conversationlist

import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.MomentThumbnail
import id.homebase.chat.moments.MomentsInWindow
import id.homebase.chat.moments.creditedTo
import id.homebase.chat.moments.momentLineThumbnails
import id.homebase.chat.moments.momentDescriptor
import id.homebase.chat.moments.momentsInWindow
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.content.MessageContent
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.uuid.Uuid

/**
 * The conversation's rows for [messages], oldest first: each day under its section, status messages as
 * system lines, and with [momentsInChat] each run of moments by one sharer as one moment line.
 */
internal fun messageListRows(
    messages: List<MessageUiModel>,
    momentsInChat: Boolean,
    self: OdinId?,
    timezone: TimeZone,
): List<MessageListContentModel> {
    val moments = if (momentsInChat) momentsInWindow(messages, self) else MomentsInWindow()
    // A send still pending or failed keeps its bubble, with the failed icon and retry.
    fun MessageUiModel.isMomentLine() = momentsInChat && dataType == ChatProtocol.ChatMomentMessageDataType &&
        isOnServer && momentDescriptor() != null && id !in moments.plain
    fun MessageUiModel.day() = userDate.toLocalDateTime(timezone).date

    class Run(val messages: MutableList<MessageUiModel>, val isMomentLine: Boolean)
    val runs = mutableListOf<Run>()
    for (msg in messages.sortedBy { it.userDate }) {
        if (msg.id in moments.leftOut) continue
        val isLine = msg.isMomentLine()
        val run = runs.lastOrNull()
        val joinsRun = isLine && run != null && run.isMomentLine &&
            run.messages[0].creditedTo(self) == msg.creditedTo(self) && run.messages.last().day() == msg.day()
        if (joinsRun) run.messages += msg else runs += Run(mutableListOf(msg), isLine)
    }
    var systemIndex = 0
    val rows = runs.map { run ->
        val first = run.messages[0]
        when {
            first.isStatusMessage -> MessageListContentModel.System(first.content, first.userDate, systemIndex++)
            run.isMomentLine -> MessageListContentModel.Moment(
                run.messages.map { it.id }, first.creditedTo(self), first.displayName, first.isFromActiveUser(self), first.userDate,
            )
            first.id in moments.plain -> MessageListContentModel.Message(first.asTakenBack())
            else -> MessageListContentModel.Message(first)
        }
    }

    return rows.groupBy { it.rowDate().toLocalDateTime(timezone).date }.flatMap { (date, dayRows) ->
        val clustered = computeClusterPositions(dayRows.filterIsInstance<MessageListContentModel.Message>())
            .associateBy { it.message.id }
        listOf(MessageListContentModel.Section(date)) + dayRows.map { row ->
            if (row is MessageListContentModel.Message) clustered[row.message.id] ?: row else row
        }
    }
}

/** Each moment line given its images from [thumbnails], by moment message id. */
internal fun List<MessageListContentModel>.withMomentThumbnails(thumbnails: Map<Uuid, MomentThumbnail>): List<MessageListContentModel> =
    map { row ->
        if (row is MessageListContentModel.Moment) row.copy(thumbnails = momentLineThumbnails(row.messageIds, thumbnails)) else row
    }

private fun MessageListContentModel.rowDate() = when (this) {
    is MessageListContentModel.Message -> message.userDate
    is MessageListContentModel.System -> userDate
    is MessageListContentModel.Moment -> userDate
    else -> error("not a message row: $this")
}

// Marked retracted, not mapped to a plain message: the row keeps the moment's action policy, so it can't be edited as text.
private fun MessageUiModel.asTakenBack(): MessageUiModel {
    val descriptor = momentDescriptor()?.takeUnless { it.isRetractedShare } ?: return this
    return copy(messageContent = MessageContent.Moment(descriptor.copy(retracted = true)))
}
