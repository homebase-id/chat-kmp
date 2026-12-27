package id.homebase.chat.data

import androidx.compose.runtime.Immutable
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.util.collapseWhitespace
import id.homebase.api.util.truncateToGraphemes
import id.homebase.chat.profilecard.ProfileCardDescriptor
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.viewonce.ViewOnceDescriptor
import id.homebase.chat.widget.PayloadPreviewKind
import id.homebase.chat.widget.mediaPayloads
import id.homebase.chat.widget.messagePlainText
import id.homebase.chat.widget.payloadPreviewKind
import kotlinx.serialization.Serializable
import kotlin.time.Instant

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

/** [word] is stored in the conversation file: never change one. [untitled] is what one with no title of its own is called. */
enum class LastMessageKind(val word: String, val payload: PayloadPreviewKind? = null, val untitled: String? = null) {
    Text("text"),
    MultipleMedia("multipleMedia", PayloadPreviewKind.MultipleMedia),
    Link("link", PayloadPreviewKind.Link),
    Location("location", PayloadPreviewKind.Location, MessageContent.UNPARSEABLE_LOCATION_LABEL),
    Sticker("sticker", PayloadPreviewKind.Sticker),
    Gif("gif", PayloadPreviewKind.Gif),
    Image("image", PayloadPreviewKind.Image),
    Video("video", PayloadPreviewKind.Video),
    Audio("audio", PayloadPreviewKind.Audio),
    File("file", PayloadPreviewKind.File),
    Poll("poll", untitled = MessageContent.UNPARSEABLE_POLL_LABEL),
    Event("event", untitled = MessageContent.UNPARSEABLE_EVENT_LABEL),
    Dice("dice", untitled = MessageContent.UNPARSEABLE_DICE_LABEL),
    Groodle("groodle", untitled = MessageContent.UNPARSEABLE_GROODLE_LABEL),
    Call("call", untitled = MessageContent.UNPARSEABLE_CALL_LABEL),
    Contact("contact", untitled = MessageContent.UNPARSEABLE_CONTACT_LABEL),
    Profile("profile", untitled = ProfileCardDescriptor.LABEL),
    FileShare("fileShare", untitled = MessageContent.UNPARSEABLE_FILE_SHARE_LABEL),
    Agent("agent", untitled = MessageContent.UNPARSEABLE_AGENT_UI_LABEL),
    ViewOncePhoto("viewOncePhoto"),
    ViewOnceVideo("viewOnceVideo"),
    Deleted("deleted"),
}

internal val PayloadPreviewKind.lastMessageKind: LastMessageKind get() = LastMessageKind.entries.first { it.payload == this }

/** Null for one that is never a row's last message, or that this app can't name. */
internal val MessageContent.lastMessageKind: LastMessageKind?
    get() = when (this) {
        is MessageContent.Poll -> LastMessageKind.Poll
        is MessageContent.Event -> LastMessageKind.Event
        is MessageContent.DiceRoll -> LastMessageKind.Dice
        is MessageContent.Groodle -> LastMessageKind.Groodle
        is MessageContent.CallEvent -> LastMessageKind.Call
        is MessageContent.ContactCard -> LastMessageKind.Contact
        is MessageContent.ProfileCard -> LastMessageKind.Profile
        is MessageContent.Location -> LastMessageKind.Location
        is MessageContent.FileShare -> LastMessageKind.FileShare
        is MessageContent.AgentUi -> LastMessageKind.Agent
        is MessageContent.ViewOnce -> when (descriptor?.kind) {
            ViewOnceDescriptor.KIND_IMAGE -> LastMessageKind.ViewOncePhoto
            ViewOnceDescriptor.KIND_VIDEO -> LastMessageKind.ViewOnceVideo
            else -> null
        }
        is MessageContent.AgentUiAction, is MessageContent.Moment, is MessageContent.Unknown -> null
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
    /** Edited or deleted for sure: the preview in the conversation file is no longer true. */
    val replacesStored: Boolean = false,
    val deliveryStatus: Int?,
    val isViewOnceOpened: Boolean = false,
    val unstoredContent: MessageContent? = null,
)

/** This, or what became of its message when [heard] is that message, edited or deleted. */
internal fun LastMessagePreview.correctedBy(heard: LastMessageHere?): LastMessagePreview =
    // Never for a difference alone: an app version that words a preview differently would write every chat at each start.
    if (heard != null && heard.at == at && heard.replacesStored && heard.preview != null) heard.preview else this

/**
 * What a conversation file is to have in place of [stored]: the [newest] message when it is read or our own and our
 * server has it, and never an older one than [stored].
 */
internal fun previewToStore(stored: LastMessagePreview?, newest: LastMessageHere?, lastRead: Instant): LastMessagePreview? = when {
    newest == null || !newest.isConfirmed || !(newest.isMine || newest.at.toInstant() <= lastRead) -> stored
    stored != null && stored.at > newest.at -> stored
    // A kind this app doesn't know: a newer app may have stored it.
    newest.preview == null -> stored?.takeIf { it.at == newest.at }
    else -> newest.preview
}

/** [at] is the message's `DriveMainIndex.userDate`. */
internal fun MessageUiModel.asLastMessage(at: UnixTimeUtc, activeUserDomain: OdinId?): LastMessageHere {
    val from = originalAuthor ?: activeUserDomain
    val preview = previewAt(at, from)
    val isConfirmed = !isPendingSend && !isFailedSend && !isUnreadable
    return LastMessageHere(
        at = at,
        preview = preview,
        from = from,
        isMine = isFromActiveUser(activeUserDomain),
        isSent = isOnServer,
        isConfirmed = isConfirmed,
        isPendingSend = isPendingSend,
        replacesStored = isDeleted || (isConfirmed && (isEdited || isAgentCardEdited)),
        deliveryStatus = messageAppData.deliveryStatus,
        isViewOnceOpened = messageContent is MessageContent.ViewOnce && payloads.isNullOrEmpty(),
        unstoredContent = messageContent.takeIf { preview == null },
    )
}

// An agent edits its card in place; no other message with typed content can be edited.
private val MessageUiModel.isAgentCardEdited: Boolean
    get() = ((messageContent as? MessageContent.AgentUi)?.descriptor?.rev ?: 0) > 0

private fun MessageUiModel.previewAt(at: UnixTimeUtc, from: OdinId?): LastMessagePreview? {
    fun preview(kind: LastMessageKind, text: String? = null, seconds: Int? = null) =
        LastMessagePreview(at = at, from = from, kind = kind.word, text = text?.cutForPreview(), seconds = seconds)

    val typed = messageContent
    // Before the deleted check: a spent view-once stays a photo or video.
    if (typed is MessageContent.ViewOnce) return typed.lastMessageKind?.let { preview(it) }
    if (isDeleted) return preview(LastMessageKind.Deleted)
    if (typed != null) return typed.lastMessageKind?.let { kind -> preview(kind, typed.displayLabel.takeIf { it != kind.untitled }) }

    val text = content.messagePlainText().ifEmpty { null }
    // The rest of a long text is a payload too, but no attachment.
    val attachments = payloads.mediaPayloads()
    val first = attachments.firstOrNull()
    val kind = payloadPreviewKind(first, hasMultiplePayloads = attachments.size > 1)?.lastMessageKind ?: LastMessageKind.Text
    return preview(
        kind = kind,
        text = text ?: if (kind == LastMessageKind.File) first?.run { filename() ?: appContent() } else null,
        seconds = if (kind == LastMessageKind.Audio) first?.audioLengthSeconds() else null,
    )
}

private const val MAX_CHARACTERS = 40

private fun String.cutForPreview(): String? {
    val line = collapseWhitespace()
    val cut = line.truncateToGraphemes(MAX_CHARACTERS)
    return (if (cut.length < line.length) cut.trimEnd() + "…" else cut).ifEmpty { null }
}
