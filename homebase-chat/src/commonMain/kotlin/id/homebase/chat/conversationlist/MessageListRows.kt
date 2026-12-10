package id.homebase.chat.conversationlist

import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.content.MessageContent
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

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
    val rows = mutableListOf<MessageListContentModel>()
    var systemIndex = 0
    for (msg in messages.sortedBy { it.userDate }) {
        val isMomentLine = momentsInChat && !msg.isDeleted &&
            (msg.messageContent as? MessageContent.Moment)?.descriptor != null
        when {
            msg.isStatusMessage -> rows += MessageListContentModel.System(msg.content, msg.userDate, systemIndex++)
            isMomentLine -> {
                val sharedByYou = msg.isFromActiveUser(self)
                val sharer = if (sharedByYou) self else msg.originalAuthor
                val run = rows.lastOrNull() as? MessageListContentModel.Moment
                if (run != null && run.sharer == sharer) {
                    rows[rows.lastIndex] = run.copy(messageIds = run.messageIds + msg.id)
                } else {
                    rows += MessageListContentModel.Moment(listOf(msg.id), sharer, msg.displayName, sharedByYou, msg.userDate)
                }
            }
            else -> rows += MessageListContentModel.Message(msg)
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

private fun MessageListContentModel.rowDate() = when (this) {
    is MessageListContentModel.Message -> message.userDate
    is MessageListContentModel.System -> userDate
    is MessageListContentModel.Moment -> userDate
    else -> error("not a message row: $this")
}
