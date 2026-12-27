package id.homebase.chat.data

import androidx.compose.runtime.Immutable
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.util.markdownToPlainPreview
import id.homebase.api.util.truncateToGraphemes
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.viewonce.ViewOnceDescriptor
import id.homebase.chat.widget.PayloadPreviewKind
import id.homebase.chat.widget.mediaPayloads
import id.homebase.chat.widget.payloadPreviewKind
import id.homebase.core.util.stripComposerLineBreakArtifacts
import kotlinx.serialization.Serializable

/**
 * What a conversation's row says of its last message: made from a message on this device, or read from the conversation
 * file, where it is kept for a device that hasn't loaded any. It says what the message is, not the text of the row,
 * which is in the language of the device that shows it.
 */
@Immutable
@Serializable
data class LastMessagePreview(
    /** When it was sent, as `DriveMainIndex.userDate` has it: which message this is. */
    val at: UnixTimeUtc,
    val from: OdinId? = null,
    /** A [LastMessageKind.word]. A string, so one from a newer app is written back as it was. */
    val kind: String = "",
    /** The text, caption, title or file name in plain text, cut; null when there is none. */
    val text: String? = null,
    /** A voice message's length. */
    val seconds: Int? = null,
) {
    val knownKind: LastMessageKind? get() = LastMessageKind.entries.firstOrNull { it.word == kind }
}

/** [word] is stored in the conversation file: never change one. */
enum class LastMessageKind(val word: String, val payload: PayloadPreviewKind? = null) {
    Text("text"),
    MultipleMedia("multipleMedia", PayloadPreviewKind.MultipleMedia),
    Link("link", PayloadPreviewKind.Link),
    Location("location", PayloadPreviewKind.Location),
    Sticker("sticker", PayloadPreviewKind.Sticker),
    Gif("gif", PayloadPreviewKind.Gif),
    Image("image", PayloadPreviewKind.Image),
    Video("video", PayloadPreviewKind.Video),
    Audio("audio", PayloadPreviewKind.Audio),
    File("file", PayloadPreviewKind.File),
    Poll("poll"),
    Event("event"),
    Dice("dice"),
    Groodle("groodle"),
    Call("call"),
    Contact("contact"),
    Profile("profile"),
    FileShare("fileShare"),
    Agent("agent"),
    ViewOncePhoto("viewOncePhoto"),
    ViewOnceVideo("viewOnceVideo"),
    Deleted("deleted"),
}

/** The newest message on this device: its [preview], and beside it what only the message itself knows and nothing stores. */
@Immutable
data class LastMessageHere(
    val at: UnixTimeUtc,
    /** Null for one with no [LastMessageKind]; [unstoredContent] then has what the row says. */
    val preview: LastMessagePreview?,
    val from: OdinId?,
    val isMine: Boolean,
    /** It reached our own server, even if a later edit of it hasn't. */
    val isSent: Boolean,
    /** Our own server has it as it is here. */
    val isConfirmed: Boolean,
    val isPendingSend: Boolean,
    val isEditedOrDeleted: Boolean = false,
    val deliveryStatus: Int?,
    val isViewOnceOpened: Boolean = false,
    val unstoredContent: MessageContent? = null,
)

/** The conversation file's preview, while it is still of the message at [at], is to become [preview]: that message was edited, deleted or removed. */
@Immutable
data class StoredPreviewFix(val at: UnixTimeUtc, val preview: LastMessagePreview?)

/** [at] is the message's `DriveMainIndex.userDate`. */
internal fun MessageUiModel.asLastMessage(at: UnixTimeUtc, activeUserDomain: OdinId?): LastMessageHere {
    val from = originalAuthor ?: activeUserDomain
    val preview = previewAt(at, from)
    return LastMessageHere(
        at = at,
        preview = preview,
        from = from,
        isMine = isFromActiveUser(activeUserDomain),
        isSent = isOnServer,
        isConfirmed = !isPendingSend && !isFailedSend && !isUnreadable,
        isPendingSend = isPendingSend,
        isEditedOrDeleted = isEdited || isDeleted,
        deliveryStatus = messageAppData.deliveryStatus,
        isViewOnceOpened = messageContent is MessageContent.ViewOnce && payloads.isNullOrEmpty(),
        unstoredContent = messageContent.takeIf { preview == null },
    )
}

private fun MessageUiModel.previewAt(at: UnixTimeUtc, from: OdinId?): LastMessagePreview? {
    fun preview(kind: LastMessageKind, text: String? = null, seconds: Int? = null) =
        LastMessagePreview(at = at, from = from, kind = kind.word, text = text?.cutForPreview(), seconds = seconds)

    val typed = messageContent
    // Before the deleted check: a spent view-once stays a photo or video.
    if (typed is MessageContent.ViewOnce) return when (typed.descriptor?.kind) {
        ViewOnceDescriptor.KIND_IMAGE -> preview(LastMessageKind.ViewOncePhoto)
        ViewOnceDescriptor.KIND_VIDEO -> preview(LastMessageKind.ViewOnceVideo)
        else -> null
    }
    if (isDeleted) return preview(LastMessageKind.Deleted)
    return when (typed) {
        is MessageContent.Poll -> preview(LastMessageKind.Poll, typed.descriptor?.let { typed.displayLabel })
        is MessageContent.Event -> preview(LastMessageKind.Event, typed.descriptor?.let { typed.displayLabel })
        is MessageContent.DiceRoll -> preview(LastMessageKind.Dice, typed.descriptor?.let { typed.displayLabel })
        is MessageContent.Groodle -> preview(LastMessageKind.Groodle, typed.descriptor?.let { typed.displayLabel })
        is MessageContent.CallEvent -> preview(LastMessageKind.Call, typed.descriptor?.let { typed.displayLabel })
        is MessageContent.ContactCard -> preview(LastMessageKind.Contact, typed.descriptor?.let { typed.displayLabel })
        is MessageContent.ProfileCard -> preview(LastMessageKind.Profile)
        is MessageContent.FileShare -> preview(LastMessageKind.FileShare, typed.descriptor?.let { typed.displayLabel })
        is MessageContent.AgentUi -> preview(LastMessageKind.Agent, typed.descriptor?.let { typed.displayLabel })
        is MessageContent.Location ->
            preview(LastMessageKind.Location, typed.descriptor?.run { caption?.ifBlank { null } ?: address.ifBlank { null } })
        is MessageContent.AgentUiAction, is MessageContent.Moment, is MessageContent.Unknown -> null
        is MessageContent.ViewOnce, null -> {
            val text = markdownToPlainPreview(content.stripComposerLineBreakArtifacts(), Int.MAX_VALUE).ifEmpty { null }
            // The rest of a long text is a payload too, but no attachment.
            val attachments = payloads.mediaPayloads()
            val first = attachments.firstOrNull()
            val payloadKind = payloadPreviewKind(first, hasMultiplePayloads = attachments.size > 1)
            val kind = LastMessageKind.entries.firstOrNull { it.payload != null && it.payload == payloadKind } ?: LastMessageKind.Text
            preview(
                kind = kind,
                text = text ?: if (kind == LastMessageKind.File) first?.run { filename() ?: appContent() } else null,
                seconds = if (kind == LastMessageKind.Audio) first?.audioLengthSeconds() else null,
            )
        }
    }
}

private const val MAX_CHARACTERS = 40

// One character can carry any number of marks, and a text too big for the header would stop the read time from being saved.
private const val MAX_LENGTH = 600

private val whitespace = Regex("\\s+")

private fun String.cutForPreview(): String? {
    val line = replace(whitespace, " ").trim()
    return (MAX_CHARACTERS downTo 1).asSequence().map { line.truncateToGraphemes(it).trimEnd() }
        .firstOrNull { it.length <= MAX_LENGTH }?.ifEmpty { null }
}
