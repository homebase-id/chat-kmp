package id.homebase.chat.data

import androidx.compose.runtime.Immutable
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.XorIdUtil
import id.homebase.chat.services.content.ActionPolicy
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.widget.hasContent
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlin.time.Instant
import kotlin.uuid.Uuid

@Immutable
data class MessageUiModel(

    val id: Uuid, // uniqueId
    /** GlobalTransitId of the payload - same across all recipients */
    val globalTransitId: Uuid?,
    /** FileId of the payload - different for each server */
    val fileId: Uuid, // fileId
    val conversationId: Uuid, // groupId
    val content: String, // the message
    val userDate: Instant, // User-specified message timestamp (from appData.userDate)
    /**
     * The value stored in `DriveMainIndex.userDate` for this message
     * (`HomebaseFile.sqlUserDateMs`), i.e. [userDate] *without* the
     * display-safety clamp to the server-stamped `transitCreated`.
     *
     * Read-bookkeeping must compare on this scale: `selectAllUnreadCount`
     * filters on the SQL column, so advancing `lastReadTime` to the clamped
     * [userDate] can leave the badge stuck on a message the user has read.
     * Rendering and ordering keep using [userDate]. Defaults to [userDate] for
     * synthetic models that have no SQL row.
     */
    val sqlUserDate: Instant = userDate,
    val modified: Instant?, // When the message was last modified
    val created: Instant, // Server-side creation timestamp
    val originalAuthor: OdinId?,
    /**
     * The wire-level sender of this message file (the identity that uploaded
     * it to the chat drive). Equal to [originalAuthor] for non-forwarded
     * messages; differs when the message is a forward — sender is the
     * forwarder, [originalAuthor] is whoever first wrote the content. Use
     * this (not [originalAuthor]) for the 1:1 XorId test.
     */
    val sender: OdinId?,
    val displayName: String,

    /** The timestamp when this file was marked as read for current user's identity */
    val localReadTimestamp: UnixTimeUtc? = null,

    /** Bare emoji strings the current identity has applied to this
     *  message. The wire format under `localAppData.localReactions` is
     *  JSON `{"emoji":"X"}` per entry; `ChatMessageStream` decodes those
     *  to plain emoji so the UI can compare against `reactionPreview`
     *  entries by simple string match. */
    val ownReactions: ImmutableList<String> = persistentListOf(),

    val isEdited: Boolean = false,
    val messageAppData: MessageAppData, // TODO: Should we copy these up into the message?
    val reactionPreview: ReactionSummary?,
    /** Tiny blurry preview thumbnail of the file */
    val previewThumbnail: EmbeddedThumb?,
    /** List of payload descriptors with metadata */
    val payloads: ImmutableList<PayloadDescriptor>?,

    val keyHeader: KeyHeader,
    val isDeleted: Boolean = false,
    val versionTag: Uuid,

    /** When true the item exists in the local-sync database only, most likey because it
     * was optimistically written but not yet sent */
    val isPendingSend: Boolean,

    /**
     * True when this message's outbox send was permanently dropped
     * (`ChatProtocol.isFailedSendTag`). Distinct from a `Failed`
     * [MessageAppData.deliveryStatus] caused by a server-side per-recipient
     * failure: this one means the local send never settled. Drives the
     * "Failed to send" status + retry affordance in Message Info.
     */
    val isFailedSend: Boolean = false,

    /** This app couldn't read it: [content] says so, and says nothing of the message itself. */
    val isUnreadable: Boolean = false,

    /** Indicates if this was created by the app/system and should be rendered differently **/
    val isStatusMessage: Boolean = false,

    /** True when this message carries [id.homebase.chat.services.ChatProtocol.MessagePinnedTag]
     *  in its localAppData — i.e. it's in the user's pinned-messages bar for this conversation. */
    val isPinned: Boolean = false,

    /** True when this message carries [id.homebase.chat.services.ChatProtocol.AutoPinDismissedTag]
     *  — the user manually unpinned it, so auto-pin must not resurrect it. */
    val isAutoPinDismissed: Boolean = false,

    /** Carries [id.homebase.chat.services.ChatProtocol.MomentHiddenTag]: I hid this moment for myself. */
    val isMomentHidden: Boolean = false,

    /** True when this message carries [id.homebase.chat.services.ChatProtocol.ManualPinnedTag]
     *  — a deliberate manual pin, so auto-expiry pruning must leave it alone. */
    val isManuallyPinned: Boolean = false,

    /**
     * Typed rich-content parsed from `appData.dataType` + `appData.content` (event
     * today; poll and doodle later). Null for plain text + media messages — those
     * keep their existing rendering path. When non-null, [content] is set to a
     * short display label suitable for notifications and the conversation-list
     * preview.
     */
    val messageContent: MessageContent? = null,

    /** `appData.dataType`, kept on a deleted message too, whose [messageContent] is gone. */
    val emergencyLocate: EmergencyLocateNotice? = null,
    val dataType: Int = 0,

    val hasMore: Boolean
) {
    fun isAuthoredBy(domain: OdinId?): Boolean = (originalAuthor == domain)

    /** Its create reached the server. An edit re-adds the pending tag (a failed one, the failed tag), but the server's versionTag stays. */
    val isOnServer: Boolean get() = versionTag != Uuid.NIL || (!isPendingSend && !isFailedSend)

    fun isEditableBy(domain: OdinId?): Boolean = isAuthoredBy(domain) && actionPolicy.allowEdit

    /** Every delete in Note to Self is a delete for me, so it leaves no tombstone. */
    val leavesNoTrace: Boolean get() = isDeleted && conversationId == ChatProtocol.ConversationWithYourselfId

    private fun soleMediaPayload(): PayloadDescriptor? = payloads
        ?.filter {
            it.key != ChatProtocol.PAYLOAD_KEY_MESSAGE_WEB &&
                it.key != ChatProtocol.PAYLOAD_KEY_LINKS &&
                it.key != ChatProtocol.DefaultPayloadKey &&
                !it.isInternalDescriptor()
        }
        ?.singleOrNull()

    /** Key of the payload when this is a media-only sticker message (solo ImageFile(isSticker = true)). */
    val stickerPayloadKey: String? by lazy {
        // A typed message (view-once above all) owns its payload; the sticker menu would leak it.
        if (messageContent != null || content.isNotBlank()) return@lazy null
        soleMediaPayload()
            ?.takeIf { it.imageFile()?.isSticker == true }
            ?.key
    }

    /** Whether "Copy image" may be offered on this message at all; each payload must still be an image. */
    val allowsImageCopy: Boolean get() = messageContent == null && !isPendingSend && !isDeleted

    fun canCopyImage(payloadKey: String): Boolean = allowsImageCopy && payloads?.any {
        it.key == payloadKey && it.isImage
    } == true

    /** The image "Copy image" copies: the gallery cell the menu was opened on, else the message's only image. */
    fun copyImageTarget(menuImageKey: String?): String? =
        (menuImageKey ?: soleMediaPayload()?.key)?.takeIf(::canCopyImage)

    val actionPolicy: ActionPolicy by lazy {
        messageContent?.actions ?: when {
            stickerPayloadKey != null -> ActionPolicy.Sticker
            content.hasContent() -> ActionPolicy.Standard
            soleMediaPayload()?.isAudio() == true -> ActionPolicy.VoiceNote
            else -> ActionPolicy.Captionless
        }
    }

    // The exit cutoff, asked by the rendered list, the pinned bar and the jump
    // coordinator alike — three copies of `userDate <= exitedAt` would drift.
    fun isHiddenByExit(exitedAt: Instant?): Boolean = exitedAt != null && userDate > exitedAt

    // null author == self (the server doesn't stamp originalAuthor on own messages).
    fun isFromActiveUser(activeDomain: OdinId?): Boolean =
        originalAuthor == null || originalAuthor == activeDomain

    /** Who Block on this message means: in a group the author it shows, in a 1:1 the other person, on a forward too. */
    fun blockTarget(isGroupConversation: Boolean): OdinId? = if (isGroupConversation) originalAuthor else sender

    /**
     * True when this message lives in a 1:1 conversation between [self] and
     * [sender] — i.e. `XorId(self, sender) == conversationId`.
     *
     * Uses [sender], NOT [originalAuthor]: the latter is content provenance
     * and may differ from sender for forwarded messages, which would
     * otherwise misclassify a forwarded 1:1 as a group.
     *
     * Returns false when [sender] is null. Callers wanting a different
     * fallback should test [sender] explicitly.
     */
    fun isOneToOne(self: OdinId): Boolean =
        sender != null && XorIdUtil.isOneToOneWithSender(
            self = self,
            sender = sender,
            messageGroupId = conversationId,
        )
}
internal val PayloadDescriptor.isImage: Boolean get() = contentType?.startsWith("image/") == true

/** Someone asked for this user's location through the emergency function. */
@Immutable
data class EmergencyLocateNotice(val author: OdinId, val name: String, val reason: String?)
