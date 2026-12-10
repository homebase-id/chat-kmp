package id.homebase.chat.conversationlist

import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.honouredRetractions
import id.homebase.chat.moments.momentDescriptor
import id.homebase.chat.moments.momentMedia
import id.homebase.chat.moments.takes
import id.homebase.chat.moments.takesAll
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
    val byId = messages.associateBy { it.id }
    val retracted = if (momentsInChat) honouredRetractions(messages, byId::get, self) else emptyMap()
    // A send still pending or failed keeps its bubble, with the failed icon and retry.
    fun MessageUiModel.isMomentLine() = momentsInChat && dataType == ChatProtocol.ChatMomentMessageDataType &&
        isOnServer && momentDescriptor() != null && !isTakenBackShare(retracted)
    fun MessageUiModel.sharer() = if (isFromActiveUser(self)) self else originalAuthor
    fun MessageUiModel.day() = userDate.toLocalDateTime(timezone).date

    val runs = mutableListOf<MutableList<MessageUiModel>>()
    for (msg in messages.sortedBy { it.userDate }) {
        if (msg.isLeftOutMoment(momentsInChat, byId::get, retracted)) continue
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
            momentsInChat && first.isTakenBackShare(retracted) -> MessageListContentModel.Message(first.asRetractedShare())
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

/**
 * A moment the list leaves out: deleted, a retraction, or a mark I hid, that [retracted] takes all of, or whose
 * loaded target is deleted or has lost the chosen media.
 */
internal fun MessageUiModel.isLeftOutMoment(
    momentsInChat: Boolean,
    loaded: (Uuid) -> MessageUiModel?,
    retracted: Map<Uuid, Set<String>?> = emptyMap(),
): Boolean {
    if (!momentsInChat || dataType != ChatProtocol.ChatMomentMessageDataType) return false
    if (isDeleted) return true
    val descriptor = momentDescriptor() ?: return false
    if (descriptor.isRetraction) return true
    if (descriptor.target == null) return false
    if (isMomentHidden || (id in retracted && retracted[id] == null)) return true
    // Only a loaded target can be seen to be gone; one outside the window still counts.
    val target = loaded(descriptor.target) ?: return false
    return target.isDeleted || target.momentMedia().none {
        (descriptor.keys == null || it.key in descriptor.keys) && !retracted.takes(id, it.key)
    }
}

/** A shared moment that is no longer one for me: its sender took it back, I hid it, or [retracted] takes all of it. */
private fun MessageUiModel.isTakenBackShare(retracted: Map<Uuid, Set<String>?>): Boolean {
    val descriptor = momentDescriptor()?.takeIf { it.isShared } ?: return false
    return descriptor.isRetractedShare || isMomentHidden || retracted.takesAll(id, momentMedia().map { it.key })
}

// Shown as the ordinary photo message it now is.
private fun MessageUiModel.asRetractedShare(): MessageUiModel {
    val descriptor = momentDescriptor() ?: return this
    return if (descriptor.isRetractedShare) this else copy(messageContent = MessageContent.Moment(descriptor.copy(retracted = true)))
}
