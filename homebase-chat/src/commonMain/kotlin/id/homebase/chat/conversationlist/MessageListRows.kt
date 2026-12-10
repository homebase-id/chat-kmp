package id.homebase.chat.conversationlist

import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.momentMedia
import id.homebase.chat.services.ChatProtocol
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
    val byId = messages.associateBy { it.id }
    fun MessageUiModel.isMoment() = momentsInChat && dataType == ChatProtocol.ChatMomentMessageDataType
    fun MessageUiModel.isMomentLine() = isMoment() && (messageContent as? MessageContent.Moment)?.descriptor != null
    // Only a loaded target can be seen to be gone; one outside the window still counts.
    fun MessageUiModel.marksSomethingGone(): Boolean {
        val descriptor = (messageContent as? MessageContent.Moment)?.descriptor ?: return false
        val target = descriptor.target?.let(byId::get) ?: return false
        return target.isDeleted || target.momentMedia().none { descriptor.keys == null || it.key in descriptor.keys }
    }
    fun MessageUiModel.sharer() = if (isFromActiveUser(self)) self else originalAuthor
    fun MessageUiModel.day() = userDate.toLocalDateTime(timezone).date

    val runs = mutableListOf<MutableList<MessageUiModel>>()
    for (msg in messages.sortedBy { it.userDate }) {
        if (msg.isMoment() && (msg.isDeleted || msg.marksSomethingGone())) continue
        val run = runs.lastOrNull()
        val joinsRun = msg.isMomentLine() && run != null && run[0].isMomentLine() &&
            run[0].sharer() == msg.sharer() && run.last().day() == msg.day()
        if (joinsRun) run += msg else runs += mutableListOf(msg)
    }
    var systemIndex = 0
    val rows = runs.map { run ->
        val first = run[0]
        when {
            first.isStatusMessage -> MessageListContentModel.System(first.content, first.userDate, systemIndex++)
            first.isMomentLine() -> MessageListContentModel.Moment(
                run.map { it.id }, first.sharer(), first.displayName, first.isFromActiveUser(self), first.userDate,
            )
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

private fun MessageListContentModel.rowDate() = when (this) {
    is MessageListContentModel.Message -> message.userDate
    is MessageListContentModel.System -> userDate
    is MessageListContentModel.Moment -> userDate
    else -> error("not a message row: $this")
}
