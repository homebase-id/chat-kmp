package id.homebase.chat.widget

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.outlined.ContactPage
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.automirrored.filled.StickyNote2
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import id.homebase.api.client.drives.files.DescriptorContent
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.LastMessageKind
import id.homebase.chat.data.LastMessagePreview
import id.homebase.chat.profilecard.ProfileCardDescriptor
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.viewonce.kindLabel
import id.homebase.chat.viewonce.ViewOnceIcon
import id.homebase.chat.viewonce.ViewOnceOpenedIcon
import id.homebase.core.ui.assets.Filesync
import id.homebase.core.ui.assets.HomebaseIcons
import id.homebase.resources.MR
import id.homebase.resources.chat_message_audio
import id.homebase.resources.chat_message_deleted
import id.homebase.resources.chat_message_file
import id.homebase.resources.chat_message_gif
import id.homebase.resources.chat_message_image
import id.homebase.resources.chat_message_link
import id.homebase.resources.chat_message_location
import id.homebase.resources.chat_message_multiple_media
import id.homebase.resources.chat_message_video
import id.homebase.resources.chat_message_voice_duration
import id.homebase.resources.chat_preview_sticker
import id.homebase.resources.chat_view_once_photo
import id.homebase.resources.chat_view_once_video
import id.homebase.core.widget.formatAudioTime
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Represents a content-type label for a message preview (e.g., "Image", "Video").
 */
data class ContentLabel(val text: String, val icon: ImageVector?)

/**
 * Content label for a typed message kind (poll, event, dice roll, groodle, or an
 * unrecognized newer kind) — the kind's icon plus its [MessageContent.displayLabel]
 * (poll question, event title, dice summary, …).
 *
 * Pure (no composition) so it is unit-testable; the labels are message content, not UI
 * chrome, so they need no localization — matching the existing notification/search path
 * that also reads [MessageContent.displayLabel].
 *
 * When you add a new typed message kind, add its branch here so it gets a preview icon.
 */
fun typedMessageContentLabel(messageContent: MessageContent?): ContentLabel? = when (messageContent) {
    is MessageContent.Poll -> ContentLabel(messageContent.displayLabel, LastMessageKind.Poll.icon)
    is MessageContent.Event -> ContentLabel(messageContent.displayLabel, LastMessageKind.Event.icon)
    is MessageContent.DiceRoll -> ContentLabel(messageContent.displayLabel, LastMessageKind.Dice.icon)
    is MessageContent.Groodle -> ContentLabel(messageContent.displayLabel, LastMessageKind.Groodle.icon)
    is MessageContent.CallEvent -> ContentLabel(messageContent.displayLabel, LastMessageKind.Call.icon)
    is MessageContent.ContactCard -> ContentLabel(messageContent.displayLabel, LastMessageKind.Contact.icon)
    is MessageContent.ProfileCard -> ContentLabel(messageContent.displayLabel, LastMessageKind.Profile.icon)
    is MessageContent.Location -> ContentLabel(messageContent.displayLabel, LastMessageKind.Location.icon)
    is MessageContent.ViewOnce -> null
    is MessageContent.FileShare -> ContentLabel(messageContent.displayLabel, LastMessageKind.FileShare.icon)
    is MessageContent.AgentUi -> ContentLabel(messageContent.displayLabel, LastMessageKind.Agent.icon)
    is MessageContent.AgentUiAction -> ContentLabel(messageContent.displayLabel, Icons.Default.TouchApp)
    is MessageContent.Moment -> ContentLabel(messageContent.displayLabel, Icons.Default.AutoAwesome)
    is MessageContent.Unknown -> ContentLabel(messageContent.displayLabel, Icons.AutoMirrored.Outlined.HelpOutline)
    null -> null
}

/**
 * Determines the content-type label for a message based on its payload descriptors.
 *
 * For a message at hand, as in ReplyPreviewBar (reply input preview); a conversation's row has a
 * [LastMessagePreview] and uses [rowLabel].
 *
 * @return ContentLabel with text and icon, or null if the message has text content to display directly
 */
@Composable
fun messageContentLabel(
    textContent: String,
    isDeleted: Boolean,
    firstPayload: PayloadDescriptor?,
    hasMultiplePayloads: Boolean,
    messageContent: MessageContent? = null,
    // Null reads the opened variant off a missing payload: a received view-once copy loses its media once spent.
    viewOnceOpened: Boolean? = null,
): ContentLabel? {
    // Before the deleted check: a spent view-once item keeps its view-once label instead of reading as deleted; "Media" only when this device never stored the live row.
    if (messageContent is MessageContent.ViewOnce) {
        val word = stringResource(messageContent.descriptor.kindLabel())
        return ContentLabel(word, if (viewOnceOpened ?: (firstPayload == null)) ViewOnceOpenedIcon else ViewOnceIcon)
    }
    if (isDeleted) {
        return ContentLabel(
            text = stringResource(MR.string.chat_message_deleted),
            icon = LastMessageKind.Deleted.icon
        )
    }

    // Typed kinds (poll/event/dice/groodle) show their kind icon + title even though their
    // preview text is non-blank — so this runs before the text early-return below.
    typedMessageContentLabel(messageContent)?.let { return it }

    if (textContent.isNotBlank()) {
        return null
    }

    val kind = payloadPreviewKind(firstPayload, hasMultiplePayloads) ?: return null
    return payloadLabel(
        kind = kind,
        fileName = (firstPayload?.filename() ?: firstPayload?.appContent())?.takeIf { it.isNotBlank() },
        // Only the in-app recorder measures a length; picked audio files carry 0.
        voiceNoteSeconds = remember(firstPayload) { firstPayload?.audioLengthSeconds() },
    )
}

/** What a conversation's row says of its last message, or null when that isn't known. */
@Composable
internal fun ConversationUiModel.rowLabel(): ContentLabel? {
    val here = lastMessageHere
    lastMessage?.let { return lastMessageLabel(it, isViewOnceOpened = here?.isViewOnceOpened == true) }
    val unstored = here?.unstoredContent ?: return null
    return messageContentLabel(
        textContent = "", isDeleted = false, firstPayload = null, hasMultiplePayloads = false,
        messageContent = unstored, viewOnceOpened = here.isViewOnceOpened,
    )
}

@Composable
private fun lastMessageLabel(message: LastMessagePreview, isViewOnceOpened: Boolean): ContentLabel? {
    val kind = message.knownKind ?: return null
    fun titled(whenUntitled: String) = ContentLabel(message.text ?: whenUntitled, kind.icon)
    return when (kind) {
        LastMessageKind.Text -> ContentLabel(message.text.orEmpty(), icon = null)
        LastMessageKind.Deleted -> ContentLabel(stringResource(MR.string.chat_message_deleted), kind.icon)
        LastMessageKind.ViewOncePhoto ->
            ContentLabel(stringResource(MR.string.chat_view_once_photo), if (isViewOnceOpened) ViewOnceOpenedIcon else kind.icon)
        LastMessageKind.ViewOnceVideo ->
            ContentLabel(stringResource(MR.string.chat_view_once_video), if (isViewOnceOpened) ViewOnceOpenedIcon else kind.icon)
        LastMessageKind.Poll -> titled(MessageContent.UNPARSEABLE_POLL_LABEL)
        LastMessageKind.Event -> titled(MessageContent.UNPARSEABLE_EVENT_LABEL)
        LastMessageKind.Dice -> titled(MessageContent.UNPARSEABLE_DICE_LABEL)
        LastMessageKind.Groodle -> titled(MessageContent.UNPARSEABLE_GROODLE_LABEL)
        LastMessageKind.Call -> titled(MessageContent.UNPARSEABLE_CALL_LABEL)
        LastMessageKind.Contact -> titled(MessageContent.UNPARSEABLE_CONTACT_LABEL)
        LastMessageKind.Profile -> titled(ProfileCardDescriptor.LABEL)
        LastMessageKind.FileShare -> titled(MessageContent.UNPARSEABLE_FILE_SHARE_LABEL)
        LastMessageKind.Agent -> titled(MessageContent.UNPARSEABLE_AGENT_UI_LABEL)
        LastMessageKind.Location -> titled(stringResource(PayloadPreviewKind.Location.labelRes()))
        LastMessageKind.MultipleMedia, LastMessageKind.Link, LastMessageKind.Sticker, LastMessageKind.Gif,
        LastMessageKind.Image, LastMessageKind.Video, LastMessageKind.Audio, LastMessageKind.File -> {
            val payload = kind.payload ?: return null
            if (message.text != null && kind != LastMessageKind.File) ContentLabel(message.text, icon = null)
            else payloadLabel(payload, fileName = message.text, voiceNoteSeconds = message.seconds)
        }
    }
}

@Composable
private fun payloadLabel(kind: PayloadPreviewKind, fileName: String?, voiceNoteSeconds: Int?): ContentLabel = when {
    kind == PayloadPreviewKind.Audio && voiceNoteSeconds != null ->
        ContentLabel(stringResource(MR.string.chat_message_voice_duration, formatAudioTime(voiceNoteSeconds)), Icons.Default.Mic)
    kind == PayloadPreviewKind.File && fileName != null -> ContentLabel(fileName, LastMessageKind.File.icon)
    else -> ContentLabel(stringResource(kind.labelRes()), LastMessageKind.entries.firstOrNull { it.payload == kind }?.icon)
}

private val LastMessageKind.icon: ImageVector?
    get() = when (this) {
        LastMessageKind.Text -> null
        LastMessageKind.MultipleMedia -> Icons.Default.PhotoLibrary
        LastMessageKind.Link, LastMessageKind.File -> Icons.Default.Description
        LastMessageKind.Location -> Icons.Default.LocationOn
        LastMessageKind.Sticker -> Icons.AutoMirrored.Filled.StickyNote2
        // GIF indicator is the 👾 emoji baked into the string (like the deleted-message
        // 🚫), so no Material icon — keeps the playful marker without an extra glyph.
        LastMessageKind.Gif -> null
        LastMessageKind.Image -> Icons.Default.Image
        LastMessageKind.Video, LastMessageKind.Audio -> Icons.Default.PlayArrow
        LastMessageKind.Poll -> Icons.Default.BarChart
        LastMessageKind.Event -> Icons.Default.Event
        LastMessageKind.Dice -> Icons.Default.Casino
        LastMessageKind.Groodle -> Icons.Default.CalendarMonth
        LastMessageKind.Call -> Icons.Default.Call
        LastMessageKind.Contact -> Icons.Outlined.ContactPage
        LastMessageKind.Profile -> Icons.Outlined.Badge
        LastMessageKind.FileShare -> HomebaseIcons.Filesync
        LastMessageKind.Agent -> Icons.Default.SmartToy
        LastMessageKind.ViewOncePhoto, LastMessageKind.ViewOnceVideo -> ViewOnceIcon
        LastMessageKind.Deleted -> Icons.Default.Block
    }

enum class PayloadPreviewKind { MultipleMedia, Link, Location, Sticker, Gif, Image, Video, Audio, File }

fun PayloadPreviewKind.labelRes(): StringResource = when (this) {
    PayloadPreviewKind.MultipleMedia -> MR.string.chat_message_multiple_media
    PayloadPreviewKind.Link -> MR.string.chat_message_link
    PayloadPreviewKind.Location -> MR.string.chat_message_location
    PayloadPreviewKind.Sticker -> MR.string.chat_preview_sticker
    PayloadPreviewKind.Gif -> MR.string.chat_message_gif
    PayloadPreviewKind.Image -> MR.string.chat_message_image
    PayloadPreviewKind.Video -> MR.string.chat_message_video
    PayloadPreviewKind.Audio -> MR.string.chat_message_audio
    PayloadPreviewKind.File -> MR.string.chat_message_file
}

fun payloadPreviewKind(firstPayload: PayloadDescriptor?, hasMultiplePayloads: Boolean): PayloadPreviewKind? = when {
    hasMultiplePayloads -> PayloadPreviewKind.MultipleMedia
    firstPayload == null -> null
    // Specific payload keys first: a Location carries a map *image* and a Link
    // carries a preview *image*, so they'd otherwise match the generic image/
    // branch below and mis-label as "Image". The key identifies the kind exactly.
    firstPayload.key == ChatProtocol.PAYLOAD_KEY_LINKS -> PayloadPreviewKind.Link
    firstPayload.key == ChatProtocol.PAYLOAD_KEY_LOCATION -> PayloadPreviewKind.Location
    // A solo transparent cut-out image carries DescriptorContent.ImageFile(isSticker=true).
    // hasMultiplePayloads is already false here, so this is the single-payload case the
    // sticker bubble (MediaMessage) recognises — surface "Sticker" instead of "Image".
    firstPayload.isImage() &&
        firstPayload.imageFile()?.isSticker == true -> PayloadPreviewKind.Sticker
    firstPayload.contentType == "image/gif" -> PayloadPreviewKind.Gif
    firstPayload.isImage() -> PayloadPreviewKind.Image
    firstPayload.isVideo() -> PayloadPreviewKind.Video
    firstPayload.isAudio() -> PayloadPreviewKind.Audio
    else -> PayloadPreviewKind.File
}
