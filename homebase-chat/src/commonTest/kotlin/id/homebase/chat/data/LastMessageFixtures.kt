package id.homebase.chat.data

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.content.MessageContent
import id.homebase.core.avatars.ConversationAvatarModel
import kotlinx.collections.immutable.toPersistentList
import kotlin.time.Instant
import kotlin.uuid.Uuid

internal fun textPreview(text: String, atMs: Long, from: OdinId? = null) =
    LastMessagePreview(at = UnixTimeUtc(atMs), from = from, kind = LastMessageKind.Text.word, text = text)

internal fun textMessageHere(
    text: String,
    atMs: Long = 0,
    from: OdinId? = null,
    isMine: Boolean = false,
    deliveryStatus: Int? = null,
) = LastMessageHere(
    at = UnixTimeUtc(atMs),
    preview = textPreview(text, atMs, from),
    from = from,
    isMine = isMine,
    isSent = true,
    isConfirmed = true,
    isPendingSend = false,
    deliveryStatus = deliveryStatus,
)

internal fun payload(contentType: String, key: String = "chat_web0", content: String? = null) =
    PayloadDescriptor(key = key, contentType = contentType, descriptorContent = content)

internal fun chatMessage(
    author: OdinId?,
    sentAtMs: Long = 0,
    content: String = "",
    messageContent: MessageContent? = null,
    payloads: List<PayloadDescriptor>? = null,
    isDeleted: Boolean = false,
    isEdited: Boolean = false,
    isPendingSend: Boolean = false,
    isFailedSend: Boolean = false,
    isUnreadable: Boolean = false,
    isOnServer: Boolean = true,
    conversationId: Uuid = Uuid.NIL,
) = MessageUiModel(
    id = Uuid.random(),
    globalTransitId = null,
    fileId = Uuid.random(),
    conversationId = conversationId,
    content = content,
    userDate = Instant.fromEpochMilliseconds(sentAtMs),
    modified = null,
    created = Instant.fromEpochMilliseconds(sentAtMs),
    originalAuthor = author,
    sender = author,
    displayName = "",
    isEdited = isEdited,
    isDeleted = isDeleted,
    isPendingSend = isPendingSend,
    isFailedSend = isFailedSend,
    isUnreadable = isUnreadable,
    versionTag = if (isOnServer) Uuid.random() else Uuid.NIL,
    messageAppData = MessageAppData(),
    reactionPreview = null,
    previewThumbnail = null,
    payloads = payloads?.toPersistentList(),
    keyHeader = KeyHeader.empty(),
    messageContent = messageContent,
    hasMore = false,
)

internal fun conversation(
    id: Uuid = Uuid.random(),
    lastReadMs: Long = 0,
    latestMs: Long = 0,
    stored: LastMessagePreview? = null,
    dirty: Boolean = false,
    isGroup: Boolean = false,
    hasHadMessages: Boolean = false,
    participants: List<OdinId> = emptyList(),
) = ConversationUiModel(
    id = id,
    name = "",
    latestMessageTimestamp = Instant.fromEpochMilliseconds(latestMs),
    avatarInitials = "",
    avatarTiny = null,
    participants = participants,
    lastRead = Instant.fromEpochMilliseconds(lastReadMs),
    dirty = dirty,
    storedPreview = stored,
    hasHadMessages = hasHadMessages,
    avatarModel = ConversationAvatarModel(type = ConversationAvatarModel.Type.GroupFallback),
    admins = emptySet(),
    isGroup = isGroup,
)
