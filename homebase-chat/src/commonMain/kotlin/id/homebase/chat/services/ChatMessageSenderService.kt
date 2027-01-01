package id.homebase.chat.services
import id.homebase.api.client.payload.PayloadReader
import id.homebase.core.config.AppConfig
import id.homebase.upload.PayloadCacheSeeder
import id.homebase.upload.PayloadBundleEncryptor
import id.homebase.upload.deleteStored
import id.homebase.upload.storedPayloadBundle
import id.homebase.upload.PayloadBundle

import co.touchlab.kermit.Logger
import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.RecipientSeals
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.PayloadDownloadService
import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.client.drives.files.RecipientTransferHistoryEntry
import id.homebase.api.client.drives.files.TransferStatus
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.drives.upload.FileUpdateInstructionSet
import id.homebase.api.client.drives.upload.PayloadDeleteKey
import id.homebase.api.client.drives.upload.PushNotificationOptions
import id.homebase.api.client.drives.upload.SendContents
import id.homebase.api.client.drives.upload.SendFileRequest
import id.homebase.api.client.drives.upload.TransferUploadStatus
import id.homebase.api.client.drives.upload.TransitOptions
import id.homebase.api.client.drives.upload.UpdateFileByUniqueIdRequest
import id.homebase.api.client.drives.upload.UpdateLocale
import id.homebase.api.client.drives.upload.UpdateManifest
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.enqueued
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.chat.ChatMessageSizer
import id.homebase.chat.moments.MomentDescriptor
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.content.MessageContentParser
import id.homebase.chat.services.convo.ConversationParticipantLookup
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.core.config.chatTargetDrive
import id.homebase.upload.withStoredCopies
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import id.homebase.api.file.SourceUnavailableException
import id.homebase.upload.MediaUploadSpec
import id.homebase.upload.UploadOutcome
import id.homebase.upload.UploadService
import kotlin.uuid.Uuid

class ChatMessageSenderService(
    private val outboxSync: OutboxSync,
    private val conversationStream: ConversationParticipantLookup,
    private val payloadBundleEncryptionService: PayloadBundleEncryptor,
    private val scope: CoroutineScope,
    private val chatMessageStream: MessageLookup,
    private val optimisticWriter: OptimisticWriter,
    private val fileOperationsProvider: FileOperationsProvider,
    private val driveFileProvider: DriveFileProvider,
    private val driveUploadProvider: DriveUploadProvider,
    private val payloadReader: PayloadReader,
    private val payloadCacheSeeder: PayloadCacheSeeder,
    private val uploadService: UploadService,
    private val payloadDownloadService: PayloadDownloadService,
    private val seals: RecipientSeals,
    private val shareSuggestionDonor: ShareSuggestionDonor = ShareSuggestionDonor(),
) : id.homebase.chat.services.convo.StatusMessageSender {
    companion object {
        private const val TAG = "ChatMessageSenderService"
        private val KEY_FAILURES = setOf(
            TransferStatus.RecipientKeysUnavailable,
            TransferStatus.RecipientIdentityReturnedSealedToUnknownKey,
        )
    }

    private val chatDrive = chatTargetDrive.alias

    /**
     * In-memory tracker of the last outbox-enqueued message uniqueId per conversation.
     * Used to chain each new message behind the previous one when the caller doesn't
     * supply a [previousMessageUniqueId], so offline pile-ups release in send order
     * rather than fanning out in parallel the moment the conversation file drains.
     *
     * Lifetime: per service instance. After app restart, the map is empty — pending
     * outbox rows already carry their persisted deps, so the chain among already-
     * queued messages survives restart; only the link between pre-restart and
     * post-restart messages resets, which is acceptable (post-restart messages
     * fall back to chaining on the conversation file id, which the queued ones
     * also depended on transitively).
     */
    private val lastEnqueuedPerConversation = mutableMapOf<Uuid, Uuid>()
    private val lastEnqueuedMutex = Mutex()

    suspend fun sendNewMessage(
        messageUniqueId: Uuid,
        conversationId: Uuid,
        messageText: String,
        previousMessageUniqueId: Uuid?,
        payloadBundle: PayloadBundle?,
        userDate: UnixTimeUtc? = null,
        dataType: Int = 0,
    ): SendMessageResult {
        val messageData = MessageAppData(
            replyId = null,
            replyPreview = null,
            message = JsonPrimitive(messageText),
            deliveryStatus = ChatDeliveryStatus.Sent.value
        )

        val built = buildMessageContentAndBundle(
            messageData,
            payloadBundle,
            fileOperationsProvider
        )

        return sendMessageInternal(
            messageUniqueId = messageUniqueId,
            conversationId = conversationId,
            content = built.headerContent,
            notificationText = "You have a new message",
            previousMessageUniqueId = previousMessageUniqueId,
            payloadBundle = built.payloadBundle,
            dataType = dataType,
            userDate = userDate,
            withSourceHashes = MessageAppData::contentWithSourceHashes,
        )
    }


    suspend fun replyToMessage(
        messageUniqueId: Uuid,
        conversationId: Uuid,
        replyTo: ReplyPreview,
        messageText: String,
        previousMessageUniqueId: Uuid?,
        payloadBundle: PayloadBundle?,
        userDate: UnixTimeUtc? = null,
        dataType: Int = 0,
    ): SendMessageResult {
        val messageData = MessageAppData(
            replyPreview = replyTo,
            message = JsonPrimitive(messageText),
            deliveryStatus = ChatDeliveryStatus.Sent.value
        )

        val built = buildMessageContentAndBundle(
            messageData,
            payloadBundle,
            fileOperationsProvider
        )

        return sendMessageInternal(
            messageUniqueId = messageUniqueId,
            conversationId = conversationId,
            content = built.headerContent,
            notificationText = "You have a new reply",
            previousMessageUniqueId = previousMessageUniqueId,
            payloadBundle = built.payloadBundle,
            dataType = dataType,
            userDate = userDate,
            withSourceHashes = MessageAppData::contentWithSourceHashes,
        )
    }


    override suspend fun sendStatusMessage(
        messageUniqueId: Uuid,
        conversationId: Uuid,
        statusMessage: StatusMessageData,
        previousMessageUniqueId: Uuid?,
        payloadBundle: PayloadBundle?,
        additionalRecipients: List<OdinId>,
        recipientOverride: List<OdinId>?,
        userDate: UnixTimeUtc?,
    ): SendMessageResult = sendMessageInternal(
        messageUniqueId = messageUniqueId,
        conversationId = conversationId,
        content = OdinSystemSerializer.serialize(statusMessage),
        notificationText = "",
        previousMessageUniqueId = previousMessageUniqueId,
        payloadBundle = payloadBundle,
        dataType = ChatProtocol.ChatStatusMessageDataType,
        isStatusMessage = true,
        additionalRecipients = additionalRecipients,
        recipientOverride = recipientOverride,
        userDate = userDate,
    )

    override suspend fun sendNextAfter(conversationId: Uuid, uniqueId: Uuid) =
        lastEnqueuedMutex.withLock { lastEnqueuedPerConversation[conversationId] = uniqueId }

    /**
     * Sends a typed rich-content message (event today; poll, doodle, dice when
     * those land). The content's JSON rides on the message header
     * (`appData.content` + `appData.dataType` from
     * [id.homebase.chat.services.content.MessageContentParser.dataTypeFor]) so
     * receivers see it without fetching a payload. The notification / chat-list
     * preview text is the content's `displayLabel`.
     *
     * Adding a new kind: implement [id.homebase.chat.services.content.MessageContent],
     * add a parser branch, and call this method. No new sender entry point.
     */
    suspend fun sendNewTypedMessage(
        messageUniqueId: Uuid,
        conversationId: Uuid,
        content: id.homebase.chat.services.content.MessageContent,
        previousMessageUniqueId: Uuid?,
        // Optional media payload riding alongside the header descriptor — e.g. an
        // Event's cover photo. The descriptor still renders header-only (no scroll
        // fetch); the payload loads progressively like any chat image. Defaults to
        // null so existing typed-kind callers are unchanged.
        payloadBundle: PayloadBundle? = null,
        userDate: UnixTimeUtc? = null,
    ): SendMessageResult = sendMessageInternal(
        messageUniqueId = messageUniqueId,
        conversationId = conversationId,
        content = id.homebase.chat.services.content.MessageContentParser.serialize(content),
        // notificationLabel is the privacy-aware wire value (defaults to
        // displayLabel; Event overrides it to a sentinel + start time so
        // the title never leaves the sender). See MessageContent.kt.
        notificationText = content.notificationLabel,
        pushNotification = content.pushesToRecipient,
        previousMessageUniqueId = previousMessageUniqueId,
        payloadBundle = payloadBundle,
        dataType = id.homebase.chat.services.content.MessageContentParser.dataTypeFor(content),
        userDate = userDate,
        withSourceHashes = if (content is MessageContent.Moment) MomentDescriptor::contentWithSourceHashes else null,
    )

    private data class ResolvedRecipients(val recipients: List<OdinId>, val isLocalOnly: Boolean)

    /**
     * Local-only is an explicit decision, never an inference from an empty lookup (#934):
     *  1. recipientOverride != null        -> caller forced the set (heal's emptyList() = intentional local-only)
     *  2. id == ConversationWithYourselfId -> note-to-self
     *  3. participants non-empty, all self -> legacy self-1:1
     * Anything else resolving to zero recipients (even after the stream's DB re-hydration
     * inside getRecipients) is a corrupt/placeholder conversation: throw instead of
     * uploading with allowDistribution=false — a real 1:1 must never be silently
     * misclassified as note-to-self and left undelivered.
     */
    private suspend fun resolveRecipients(
        conversationId: Uuid,
        additionalRecipients: List<OdinId> = emptyList(),
        recipientOverride: List<OdinId>? = null,
    ): ResolvedRecipients {
        val recipients = conversationStream.getRecipients(
            conversationId = conversationId,
            additionalRecipients = additionalRecipients,
            recipientOverride = recipientOverride,
        )
        if (recipients.isNotEmpty()) return ResolvedRecipients(recipients, isLocalOnly = false)
        if (recipientOverride != null) return ResolvedRecipients(recipients, isLocalOnly = true)
        if (conversationId == ChatProtocol.ConversationWithYourselfId) {
            return ResolvedRecipients(recipients, isLocalOnly = true)
        }
        // Re-read AFTER getRecipients — its hydration may have replaced the in-memory row.
        val participants = conversationStream.getConversationById(conversationId)?.participants
        if (!participants.isNullOrEmpty()) {
            return ResolvedRecipients(recipients, isLocalOnly = true) // all-self legacy 1:1
        }
        error(
            "No recipients resolved for conversation $conversationId (participants missing) — " +
                "refusing local-only send"
        )
    }

    private suspend fun sendMessageInternal(
        messageUniqueId: Uuid,
        conversationId: Uuid,
        content: String,
        notificationText: String,
        previousMessageUniqueId: Uuid?,
        payloadBundle: PayloadBundle?,
        pushNotification: Boolean = true,
        dataType: Int = 0,
        isStatusMessage: Boolean = false,
        additionalRecipients: List<OdinId> = emptyList(),
        userDate: UnixTimeUtc? = null,
        recipientOverride: List<OdinId>? = null,
        keyHeader: KeyHeader = KeyHeader.newRandom16(),
        withSourceHashes: ((content: String, hashes: Map<String, Uuid>) -> String)? = null,
    ): SendMessageResult {
        Logger.d(tag = TAG) { "sendMessageInternal: starting message=$messageUniqueId conversation=$conversationId" }

        val conversation =
            conversationStream.getConversationById(conversationId) ?: error("no conversation found")

        if (!isStatusMessage && conversation.hasLeft()) {
            error("Cannot send messages to a group you have left")
        }

        val (recipients, isLocalOnly) = resolveRecipients(
            conversationId = conversationId,
            additionalRecipients = additionalRecipients,
            recipientOverride = recipientOverride,
        )

        val effectiveNotificationText = pushText(notificationText, conversation, recipients)

        Logger.d(tag = TAG) {
            "sendMessageInternal: encrypting message=$messageUniqueId " +
                "conversation=$conversationId " +
                "recipients=${recipients.size} " +
                "recipientIds=${recipients.map { it.domainName }} " +
                "isLocalOnly=$isLocalOnly " +
                "payloads=${payloadBundle?.payloads?.size ?: 0}"
        }
        val effectiveUserDate = userDate ?: UnixTimeUtc.now()
        val isViewOnce = dataType == ChatProtocol.ChatViewOnceMessageDataType
        // previewThumbs pass through encryptBundle unchanged, so derive the preview from the
        // plaintext bundle here — UploadService doesn't need to hand the encrypted result back.
        val unecryptedMetadata =
            UploadFileMetadata(
                allowDistribution = !isLocalOnly,
                isEncrypted = true,
                appData = UploadAppFileMetaData(
                    uniqueId = messageUniqueId,
                    groupId = conversationId,
                    fileType = ChatProtocol.MessageFileType,
                    dataType = dataType,
                    userDate = effectiveUserDate.milliseconds,
                    content = content,
                    previewThumbnail = payloadBundle?.previewThumbs?.takeUnless { isViewOnce }?.minByOrNull {
                        it.pixelWidth
                    })
            )

        // Determine the outbox dependency (the shared UploadService enqueues with it):
        //   1. If the caller supplied an explicit previousMessageUniqueId, use it.
        //   2. Otherwise, chain on the last message we enqueued in THIS conversation
        //      (in-memory tracker) so messages typed while offline release in send
        //      order rather than fanning out in parallel the moment the conversation
        //      file drains.
        //   3. If this is the first message we enqueue in the conversation since the
        //      service started, fall back to the conversation file's uniqueId. For a
        //      brand-new conversation the conversation file is still in the outbox,
        //      so the message waits — closes the orphan-recovery race on the
        //      recipient side. For an active conversation the conversation file row
        //      is gone, so the dep resolves immediately via the `NOT EXISTS` guard
        //      in the outbox checkout SQL — no overhead.
        val effectiveDep = previousMessageUniqueId
            ?: lastEnqueuedMutex.withLock { lastEnqueuedPerConversation[conversationId] }
            ?: conversationId

        // The shared upload pipeline owns the spine: encrypt (fail soft on a missing source) →
        // encrypt metadata → build request → outbox enqueue (the success gate) → seed cache →
        // optimistic write. Chat keeps the bits below: dependency chaining, lastEnqueued
        // tracking, and the share suggestion.
        val outcome = uploadService.upload(
            MediaUploadSpec(
                driveId = chatDrive,
                uniqueId = messageUniqueId,
                keyHeader = keyHeader,
                bundle = payloadBundle,
                metadata = unecryptedMetadata,
                transit = TransitOptions(
                    recipients = recipients,
                    sendContents = SendContents.All,
                    useAppNotification = pushNotification && !isStatusMessage && !isLocalOnly,
                    appNotificationOptions = newMessagePush(conversationId, messageUniqueId, effectiveNotificationText),
                ),
                dependencyUniqueId = effectiveDep,
                priority = 1,
                originalRecipientCount = recipients.size,
                // View-once bytes must not land in the payload cache or carry any thumbnail.
                seedCache = !isViewOnce,
                omitThumbnails = isViewOnce,
                withSourceHashes = withSourceHashes,
            ),
            scope = scope,
        )

        when (outcome) {
            is UploadOutcome.Enqueued -> Unit
            is UploadOutcome.SourceMissing ->
                // Fail soft (#844): a raw pre-encryption source was gone — no row was enqueued.
                // Throw so MessageActionsHandler surfaces the "re-pick" prompt (the prior contract).
                throw SourceUnavailableException(outcome.missingPaths.firstOrNull() ?: "")
            is UploadOutcome.AlreadyQueued,
            is UploadOutcome.WouldStrandCreate,
            is UploadOutcome.Failed ->
                error("Failed to send chat message (outbox: $outcome)")
        }

        // Record this message as the new chain tail for the conversation. Done after
        // a successful enqueue so a failure doesn't leave a dangling pointer that
        // future messages would chain to a never-enqueued id (which `NOT EXISTS`
        // would resolve immediately, undoing the chain).
        lastEnqueuedMutex.withLock {
            lastEnqueuedPerConversation[conversationId] = messageUniqueId
        }
        Logger.d(tag = TAG) { "sendMessageInternal: enqueued message=$messageUniqueId dep=$effectiveDep" }

        // Best-effort share suggestion
        try {
            val conversation = conversationStream.getConversationById(conversationId)
            if (conversation != null) {
                shareSuggestionDonor.donateAfterSend(
                    conversationId = conversationId,
                    conversationName = conversation.getDisplayName(),
                    isGroup = conversation.isGroupConversation,
                    participantNames = recipients.map { it.domainName },
                )
            }
        } catch (_: Exception) {
            // Non-critical
        }

        return SendMessageResult(uniqueId = messageUniqueId)
    }

    suspend fun updateMessage(
        messageId: Uuid,
        versionTag: Uuid,
        content: String,
    ): UpdateMessageResult {

        // grab the existing message
        val msg = chatMessageStream.getMessage(messageId)
            ?: throw IllegalArgumentException("message not found")

        if (msg.versionTag != versionTag) {
            error("VersionTag mismatch")
        }

        // An edit must not move userDate: MessageUiModel.userDate is clamped for
        // display (minOf(rawUserDate, authorSpecificDate) in MessageMapper), so
        // re-stamping from it can lower appData.userDate below the SQL
        // DriveMainIndex.userDate — the conversation-list preview refresh guards
        // then reject the edit and the overview blanks (#900). Read the original
        // value off the header file; `modified` already reflects the edit time.
        val originalUserDateMs = chatMessageStream.getMessageFile(messageId)
            ?.fileMetadata?.appData?.userDate
            ?: msg.userDate.toEpochMilliseconds()

        val keyHeader = KeyHeader(
            iv = ByteArrayUtil.getRndByteArray(16),
            aesKey = msg.keyHeader.aesKey
        )

        val (recipients, isLocalOnly) = resolveRecipients(msg.conversationId)

        // If the original create is still queued (never reached the server),
        // editing must keep it a *create*. Downgrading to an UpdateFile would
        // delete the pending create (they share uniqueId) and then fail
        // permanently with "Could not find file" — losing the message. Amend
        // the queued create in place, preserving its media payloads.
        val pendingCreate = outboxSync.pendingUploadFileRequest(chatDrive, messageId)
        if (pendingCreate != null) {
            val createKey = pendingCreate.keyHeader
            // First delivery: the recipient never saw a prior version, so this
            // is not an "edit" — don't stamp isEdited.
            val createMessageData = msg.messageAppData.copy(
                deliveryStatus = ChatDeliveryStatus.Sending.value,
                message = JsonPrimitive(content),
                isEdited = false
            )
            // Typed kinds (Event/DiceRoll/Groodle/Poll) keep their raw descriptor as
            // the header content; only plain text/media use the envelope builder (see
            // the normal update path below for the full rationale).
            val isRawHeaderContent = MessageContentParser.usesRawHeaderContent(msg.messageContent)
            val createBuilt = if (isRawHeaderContent) null else buildMessageContentAndBundle(
                preVersionedMessageData = createMessageData,
                payloadBundle = null,
                fileOperationsProvider = fileOperationsProvider
            )
            val createMetadata = UploadFileMetadata(
                allowDistribution = !isLocalOnly,
                isEncrypted = true,
                // No versionTag — this is a create, not an update.
                appData = UploadAppFileMetaData(
                    uniqueId = messageId,
                    groupId = msg.conversationId,
                    fileType = ChatProtocol.MessageFileType,
                    dataType = msg.messageContent?.let { MessageContentParser.dataTypeFor(it) } ?: 0,
                    userDate = originalUserDateMs,
                    content = createBuilt?.headerContent ?: content,
                    previewThumbnail = msg.previewThumbnail
                )
            )
            // Re-encrypt the (possibly new) text-overflow payload with the same
            // aesKey the create's media payloads already use, so everything in
            // the amended request stays decryptable with one keyHeader. Typed kinds
            // have no overflow payload (descriptor is header-only).
            val encryptedOverflow = createBuilt?.payloadBundle?.let {
                payloadBundleEncryptionService.encryptBundle(messageId, it, createKey.aesKey, scope)
            }?.payloads ?: emptyList()
            val amended = amendPendingCreate(
                existingCreate = pendingCreate,
                encryptedMetadata = createMetadata.encryptContent(createKey),
                encryptedOverflowPayloads = encryptedOverflow
            )
            val waitsFor = outboxSync.pendingRowSnapshot(chatDrive, messageId)?.dependencyUniqueId
            val enqueued = outboxSync.replaceEnqueue(amended, priority = 1, dependencyUniqueId = waitsFor)
            if (!enqueued.enqueued) error("Failed to update chat message (outbox: $enqueued)")
            optimisticWriter.writeUpdate(
                driveId = chatDrive,
                keyHeader = createKey,
                unecryptedMetadata = createMetadata
            )
            Logger.d(tag = TAG) { "updateMessage: coalesced edit into still-pending create uniqueId=$messageId" }
            return UpdateMessageResult(uniqueId = messageId)
        }

        // Typed kinds (Event/DiceRoll/Groodle/Poll) store the raw descriptor JSON
        // verbatim in appData.content; only plain text / media use the MessageAppData
        // envelope that buildMessageContentAndBundle produces. Wrapping a descriptor
        // in the envelope strips its required fields and makes it unparseable on the
        // next read, so for typed kinds write `content` straight through and leave the
        // message's existing payloads (e.g. an Event cover photo) untouched.
        val isRawHeaderContent = MessageContentParser.usesRawHeaderContent(msg.messageContent)

        val messageData = msg.messageAppData.copy(
            deliveryStatus = ChatDeliveryStatus.Sending.value,
            message = JsonPrimitive(content),
            isEdited = true
        )

        val built = if (isRawHeaderContent) null else buildMessageContentAndBundle(
            preVersionedMessageData = messageData,
            payloadBundle = null,
            fileOperationsProvider = fileOperationsProvider
        )

        val headerContent = built?.headerContent ?: content
        val payloads = built?.payloadBundle?.payloads ?: emptyList()

        val toDeletePayloads =
            if (!isRawHeaderContent && payloads.isEmpty())
                listOf(PayloadDeleteKey(ChatProtocol.DefaultPayloadKey))
            else
                emptyList()

        val unecryptedMetadata = UploadFileMetadata(
            allowDistribution = !isLocalOnly,
            isEncrypted = true,
            versionTag = versionTag,
            appData = UploadAppFileMetaData(
                uniqueId = messageId,
                groupId = msg.conversationId,
                fileType = ChatProtocol.MessageFileType,
                dataType = msg.messageContent?.let { MessageContentParser.dataTypeFor(it) } ?: 0,
                userDate = originalUserDateMs,
                content = headerContent,
                previewThumbnail = msg.previewThumbnail
            )
        )

        val manifest =
            UpdateManifest.build(
                payloads = payloads,
                toDeletePayloads = toDeletePayloads,
                thumbnails = null,
                generatePayloadIv = unecryptedMetadata.isEncrypted
            )

        val request = UpdateFileByUniqueIdRequest(
            driveId = chatDrive,
            uniqueId = messageId,
            keyHeader = keyHeader,
            instructions = FileUpdateInstructionSet(
                transferIv = ByteArrayUtil.getRndByteArray(16),
                locale = UpdateLocale.Local,
                recipients = recipients,
                manifest = manifest,
                useAppNotification = false,
                appNotificationOptions = null
            ),
            metadata = unecryptedMetadata.encryptContent(keyHeader),
            payloads = payloads,
            thumbnails = emptyList()
        )

        try {

            val enqueued = outboxSync.replaceEnqueue(
                request,
                priority = 1,
                dependencyUniqueId = null,
            )

            if (!enqueued.enqueued) {
                error("Failed to update chat message (outbox: $enqueued)")
            }

            optimisticWriter.writeUpdate(
                driveId = chatDrive,
                keyHeader = keyHeader,
                unecryptedMetadata = unecryptedMetadata
            )

            return UpdateMessageResult(uniqueId = messageId)

        } catch (t: Throwable) {
            Logger.e("ChatMessageSenderService", t)
        }

        error("Failed to update chat message")
    }

    /**
     * Retries a message whose send permanently failed ([ChatProtocol.isFailedSendTag]).
     * Decides create-vs-update by asking the server whether the uniqueId exists:
     *
     * 1. **Server absent** — the original create never landed: re-enqueue an
     *    [UploadFileRequest], reusing the file's original [KeyHeader] so the
     *    recovered pre-encrypted payloads (seeded into the payload cache at
     *    send time by [PayloadCacheSeeder]) stay decryptable. If any media
     *    payload's bytes are gone (cache evicted), refuses with
     *    [ResendOutcome.UnrecoverableMedia] rather than silently sending a
     *    text-only message.
     * 2. **Server present** — a later edit's update failed: enqueue an
     *    [UpdateFileByUniqueIdRequest] stamped with the SERVER's current
     *    versionTag, re-attaching the payloads fetched back off the drive.
     *
     * Deliberately does NOT reuse [sendMessageInternal] — it mints a fresh
     * [KeyHeader.newRandom16], which would orphan the existing encrypted payloads.
     *
     * On success the local tags swap failed→pending ([tagsForRetry]) so the
     * bubble shows *Sending* again; the outbox outcome then drives the final
     * state exactly like a first send.
     *
     * Known edge: retrying a failed *edit* of an overflow-length (>header) text
     * resends the full text recovered via [MessageLookup.loadFullMessage]; if
     * that overflow payload is itself unrecoverable, the header preview is sent.
     */
    suspend fun resendMessage(messageId: Uuid): ResendOutcome {
        val msg = chatMessageStream.getMessage(messageId)
            ?: return ResendOutcome.Failed(IllegalArgumentException("message not found: $messageId"))
        val file = chatMessageStream.getMessageFile(messageId)
            ?: return ResendOutcome.Failed(IllegalArgumentException("message file not found: $messageId"))

        // Safety net — the Retry button isn't shown for a queued message, but if
        // a row appeared in the meantime the pending send already covers this.
        if (outboxSync.pendingUploadType(chatDrive, messageId) != null) {
            Logger.i(tag = TAG) { "resendMessage: uniqueId=$messageId already queued in outbox — no-op" }
            return ResendOutcome.AlreadyQueued
        }

        val serverFile = try {
            driveFileProvider.getFileHeaderByUid(chatDrive, messageId)
        } catch (e: Exception) {
            Logger.w(throwable = e, tag = TAG) { "resendMessage: server check failed for uniqueId=$messageId" }
            return ResendOutcome.Failed(e)
        }

        // Recover the media payloads as pre-encrypted bytes (seeded cache first,
        // then the server). The text overflow is excluded — it's rebuilt from
        // plaintext below.
        val recovered = resendablePayloads(
            file = file,
            driveId = chatDrive,
            byteSource = payloadReader.resendSource(),
            fileOps = fileOperationsProvider,
            excludeKeys = setOf(ChatProtocol.DefaultPayloadKey),
            tempPrefix = "retry",
            logTag = TAG,
        )
        val mediaKeys = file.fileMetadata.payloads.orEmpty()
            .filterNot { it.keyEquals(ChatProtocol.DefaultPayloadKey) }
            .map { it.key }
            .toSet()
        val recoverability = retryRecoverability(
            serverPresent = serverFile != null,
            mediaKeys = mediaKeys,
            availableMediaKeys = mediaKeys - recovered.unavailableKeys.toSet(),
        )
        if (recoverability == RetryRecoverability.UnrecoverableMedia) {
            Logger.w(tag = TAG) {
                "resendMessage: uniqueId=$messageId has unrecoverable media (${recovered.unavailableKeys}) — refusing to resend"
            }
            return ResendOutcome.UnrecoverableMedia
        }

        // Rebuild the text header (and overflow payload, if the full text doesn't
        // fit the header) from the locally readable full text.
        val hasOverflow = file.fileMetadata.payloads.orEmpty()
            .any { it.keyEquals(ChatProtocol.DefaultPayloadKey) }
        val fullText = if (hasOverflow) {
            chatMessageStream.loadFullMessage(msg.conversationId, messageId)
                ?: msg.messageAppData.getMessage()
        } else {
            msg.messageAppData.getMessage()
        }
        val messageData = msg.messageAppData.copy(
            message = JsonPrimitive(fullText),
            deliveryStatus = ChatDeliveryStatus.Sending.value,
        )
        val built = buildMessageContentAndBundle(
            preVersionedMessageData = messageData,
            payloadBundle = null,
            fileOperationsProvider = fileOperationsProvider,
        )

        val (recipients, isLocalOnly) = try {
            resolveRecipients(msg.conversationId)
        } catch (e: IllegalStateException) {
            Logger.e(throwable = e, tag = TAG) { "resendMessage: recipient resolution failed uniqueId=$messageId" }
            return ResendOutcome.Failed(e)
        }

        val enqueueOutcome = try {
            when (recoverability) {
                RetryRecoverability.Create -> resendAsCreate(
                    messageId, msg, file, built, recovered, recipients, isLocalOnly,
                )
                RetryRecoverability.Update -> resendAsUpdate(
                    messageId, msg, file, serverFile!!, built, recovered, recipients, isLocalOnly,
                )
                RetryRecoverability.UnrecoverableMedia -> error("unreachable")
            }
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "resendMessage: enqueue failed uniqueId=$messageId" }
            return ResendOutcome.Failed(e)
        }

        // Flip the bubble back to *Sending* — the exact inverse of markSendFailed.
        try {
            optimisticWriter.updateLocalTags(
                chatDrive,
                messageId,
                tagsForRetry(file.fileMetadata.localAppData?.tags.orEmpty()),
            )
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "resendMessage: tag swap failed (non-fatal) uniqueId=$messageId" }
        }
        Logger.i(tag = TAG) { "resendMessage: enqueued $enqueueOutcome uniqueId=$messageId" }
        return enqueueOutcome
    }

    /** The sends in [history] that failed and may be made again: not to someone no longer in the conversation, nor once I left it. */
    suspend fun sendsToRetry(conversationId: Uuid, history: List<RecipientTransferHistoryEntry>): List<RecipientTransferHistoryEntry> {
        val failed = history.filter {
            it.hasFailed && it.latestTransferStatus != TransferStatus.SourceFileDoesNotAllowDistribution
        }
        if (failed.isEmpty()) return failed
        val members = conversationStream.getRecipients(conversationId)
        if (conversationStream.getConversationById(conversationId)?.hasLeft() == true) return emptyList()
        return failed.filter { OdinId(it.recipient) in members }
    }

    /** Sends [msg], already on my server, again to the recipients of [failed] ([sendsToRetry]) only, telling [queued] whom it was queued for. */
    suspend fun sendAgain(msg: MessageUiModel, failed: List<RecipientTransferHistoryEntry>, queued: (Set<OdinId>) -> Unit) {
        withContext(NonCancellable) {
            val label = msg.messageContent?.notificationLabel
                ?: if (msg.messageAppData.replyPreview != null) "You have a new reply" else "You have a new message"
            val text = conversationStream.getConversationById(msg.conversationId)
                ?.let { pushText(label, it, conversationStream.getRecipients(msg.conversationId)) } ?: label
            seals.dropKeys(failed.filter { it.latestTransferStatus in KEY_FAILURES }.map { OdinId(it.recipient) })
            // An edit since [msg] was read has another IV, and a seal under the old one is refused.
            val keyHeader = chatMessageStream.getMessage(msg.id)?.keyHeader ?: msg.keyHeader
            val pushes = msg.messageContent?.pushesToRecipient != false
            // Someone who has an earlier version of the message was notified then; an edit never notifies.
            failed.groupBy({ pushes && it.latestSuccessfullyDeliveredVersionTag == null }, { OdinId(it.recipient) }).forEach { (push, to) ->
                val result = driveUploadProvider.sendFile(
                    chatDrive,
                    msg.fileId,
                    SendFileRequest(
                        recipients = to,
                        recipientKeyHeaders = seals.seal(chatDrive, to, keyHeader),
                        useAppNotification = push,
                        appNotificationOptions = if (push) newMessagePush(msg.conversationId, msg.id, text) else null,
                    ),
                )
                queued(result.recipientStatus.filterValues { it == TransferUploadStatus.Enqueued }.keys)
            }
        }
    }

    private fun ConversationUiModel.hasLeft() = conversationState == ConversationState.Left ||
        conversationState == ConversationState.RejoinPending || conversationState == ConversationState.Removed

    private fun pushText(text: String, conversation: ConversationUiModel, recipients: List<OdinId>) = when {
        recipients.size <= 1 -> text
        conversation.name.isNotBlank() -> "$text in ${conversation.name}"
        else -> "$text in a group chat"
    }

    private fun newMessagePush(conversationId: Uuid, messageId: Uuid, text: String) = PushNotificationOptions(
        appId = AppConfig.APP.id.toString(),
        typeId = conversationId.toString(),
        tagId = messageId.toString(),
        silent = false,
        unEncryptedMessage = text,
    )

    private suspend fun resendAsCreate(
        messageId: Uuid,
        msg: MessageUiModel,
        file: HomebaseFile,
        built: MessageBuildResult,
        recovered: ResendablePayloads,
        recipients: List<OdinId>,
        isLocalOnly: Boolean,
    ): ResendOutcome {
        // Re-encrypt the rebuilt text-overflow payload (if any) with the file's
        // original aesKey so it stays decryptable alongside the recovered media.
        val encryptedOverflow = built.payloadBundle?.let {
            payloadBundleEncryptionService.encryptBundle(messageId, it, file.keyHeader.aesKey, scope)
        }?.payloads ?: emptyList()

        val unecryptedMetadata = UploadFileMetadata(
            allowDistribution = !isLocalOnly,
            isEncrypted = true,
            appData = UploadAppFileMetaData(
                uniqueId = messageId,
                groupId = msg.conversationId,
                fileType = ChatProtocol.MessageFileType,
                dataType = file.fileMetadata.appData.dataType ?: 0,
                // Keep the original un-clamped userDate on retry (#900) —
                // msg.userDate is the clamped display value.
                userDate = file.fileMetadata.appData.userDate
                    ?: msg.userDate.toEpochMilliseconds(),
                content = built.headerContent,
                previewThumbnail = msg.previewThumbnail,
            ),
        )
        val request = UploadFileRequest(
            driveId = chatDrive,
            keyHeader = file.keyHeader,
            metadata = unecryptedMetadata.encryptContent(file.keyHeader),
            transitOptions = TransitOptions(
                recipients = recipients,
                sendContents = SendContents.All,
                useAppNotification = !isLocalOnly && msg.messageContent?.pushesToRecipient != false,
                appNotificationOptions = newMessagePush(
                    msg.conversationId, messageId, msg.messageContent?.notificationLabel ?: "You have a new message",
                ),
            ),
            payloads = recovered.payloads + encryptedOverflow,
            thumbnails = recovered.thumbnails,
        )
        val enqueued = outboxSync.tryEnqueue(request, priority = 1, dependencyUniqueId = null)
        if (!enqueued.enqueued) return ResendOutcome.Failed(IllegalStateException("outbox refused the retry create: $enqueued"))
        return ResendOutcome.EnqueuedCreate
    }

    private suspend fun resendAsUpdate(
        messageId: Uuid,
        msg: MessageUiModel,
        file: HomebaseFile,
        serverFile: HomebaseFile,
        built: MessageBuildResult,
        recovered: ResendablePayloads,
        recipients: List<OdinId>,
        isLocalOnly: Boolean,
    ): ResendOutcome {
        // Raw (not pre-encrypted) overflow — the uploader encrypts it with the
        // manifest-generated iv, exactly like updateMessage's update branch.
        val overflowPayloads = built.payloadBundle?.payloads ?: emptyList()
        val toDeletePayloads =
            if (overflowPayloads.isEmpty())
                listOf(PayloadDeleteKey(ChatProtocol.DefaultPayloadKey))
            else
                emptyList()

        val unecryptedMetadata = UploadFileMetadata(
            allowDistribution = !isLocalOnly,
            isEncrypted = true,
            // The SERVER's current versionTag — the local one is stale (the
            // failed update bumped nothing server-side).
            versionTag = serverFile.fileMetadata.versionTag,
            appData = UploadAppFileMetaData(
                uniqueId = messageId,
                groupId = msg.conversationId,
                fileType = ChatProtocol.MessageFileType,
                dataType = file.fileMetadata.appData.dataType ?: 0,
                // Keep the original un-clamped userDate on retry (#900) —
                // msg.userDate is the clamped display value.
                userDate = file.fileMetadata.appData.userDate
                    ?: msg.userDate.toEpochMilliseconds(),
                content = built.headerContent,
                previewThumbnail = msg.previewThumbnail,
            ),
        )
        val request = buildResendUpdateRequest(
            driveId = chatDrive,
            messageId = messageId,
            keyHeader = KeyHeader(
                iv = ByteArrayUtil.getRndByteArray(16),
                aesKey = file.keyHeader.aesKey,
            ),
            unencryptedMetadata = unecryptedMetadata,
            recipients = recipients,
            payloads = recovered.payloads + overflowPayloads,
            toDeletePayloads = toDeletePayloads,
            thumbnails = recovered.thumbnails,
        )
        val enqueued = outboxSync.replaceEnqueue(request, priority = 1, dependencyUniqueId = null)
        if (!enqueued.enqueued) return ResendOutcome.Failed(IllegalStateException("outbox refused the retry update: $enqueued"))
        return ResendOutcome.EnqueuedUpdate
    }


    suspend fun forwardMessage(
        sourceMessageUniqueId: Uuid,
        targetConversationIds: List<Uuid>
    ): List<SendMessageResult> {
        val sourceFile = chatMessageStream.getMessageFile(sourceMessageUniqueId)
            ?: throw IllegalArgumentException("source message not found: $sourceMessageUniqueId")

        val sourceContent = sourceFile.fileMetadata.appData.content
            ?: throw IllegalArgumentException("source message has no content")

        // Preserve the source's dataType so a forwarded Location stays
        // header-tagged as a Location (and any future payload-bearing kind
        // does the same automatically). Sources that pre-date the kind
        // tagging carry dataType=0; their forwards inherit that — accepting
        // the same backwards-incompatibility we accept on the original
        // wire-level messages.
        val sourceDataType = sourceFile.fileMetadata.appData.dataType ?: 0
        // Forwarding never makes a moment elsewhere: a shared one goes as an ordinary media message, its description the text.
        val sharedMoment = (MessageContentParser.parse(sourceDataType, sourceContent) as? MessageContent.Moment)?.descriptor
            ?.takeIf { it.isShared }
        val forwardedDataType = if (sharedMoment != null) 0 else sourceDataType
        val content = sharedMoment?.let {
            OdinSystemSerializer.serialize(
                MessageAppData(message = JsonPrimitive(it.description.orEmpty()), sourceHashesJson = it.sourceHashesJson),
            )
        } ?: sourceContent

        val typed = MessageContentParser.parse(forwardedDataType, content)
        require(typed?.actions?.allowForward != false) { "dataType $forwardedDataType cannot be forwarded" }
        val rawHeader = MessageContentParser.usesRawHeaderContent(typed)
        if (rawHeader) {
            // The descriptor IS the header content for these kinds. Round-tripping it through the
            // MessageAppData envelope drops every field the descriptor requires, so the receiver
            // parses the forward into a null descriptor and paints the unsupported-format chip.
            //
            // Size is re-checked here rather than trusted: a received card passed the *sending*
            // client's limit, not ours, and the descriptor's own caps are in codepoints — ten
            // non-BMP phones and ten emails clear isValid() at roughly 11 KB of UTF-8. Without
            // this the forward throws out of validateMetadata inside a fire-and-forget send and
            // surfaces as a failed bubble with no reason.
            require(HomebaseProtocol.fitsHeaderContent(content)) {
                "forwarded header content is ${HomebaseProtocol.encryptedHeaderContentBytes(content)} bytes encrypted, over ${HomebaseProtocol.MaxHeaderContentBytes}"
            }
        }
        val messageAppData = if (rawHeader) null else try {
            OdinSystemSerializer.deserialize<MessageAppData>(content)
        } catch (e: Exception) {
            throw IllegalArgumentException("Failed to deserialize source message content for $sourceMessageUniqueId: ${content.take(200)}", e)
        }

        // Built once and shared by the targets; whatever no upload takes is deleted below.
        val media = buildMediaPayloadBundle(sourceFile)
        var originalTried = false
        try {
            val built = if (messageAppData == null) {
                MessageBuildResult(headerContent = content, payloadBundle = media)
            } else {
                val fullText = (if (sharedMoment != null) null else chatMessageStream.loadFullMessage(
                    conversationId = sourceFile.fileMetadata.appData.groupId!!,
                    messageId = sourceMessageUniqueId
                )) ?: messageAppData.getMessage()

                buildMessageContentAndBundle(
                    preVersionedMessageData = messageAppData.copy(
                        replyPreview = null,
                        message = JsonPrimitive(fullText),
                        deliveryStatus = ChatDeliveryStatus.Sent.value,
                        isEdited = false,
                    ),
                    payloadBundle = media,
                    fileOperationsProvider = fileOperationsProvider
                )
            }

            // The outbox deletes a sent row's files, so every target but the last sends its own copy.
            val bundle = built.payloadBundle
            // Stored payloads only decrypt under the source's key; anything else gets a key of its own.
            val reusesSourceKey = bundle?.payloads.orEmpty().any { it.isPreEncrypted }
            return targetConversationIds.mapIndexed { index, conversationId ->
                val messageId = Uuid.random()
                val last = index == targetConversationIds.lastIndex
                val own = if (last) bundle.also { originalTried = true } else bundle?.withStoredCopies(fileOperationsProvider)
                try {
                    sendMessageInternal(
                        messageUniqueId = messageId,
                        conversationId = conversationId,
                        content = built.headerContent,
                        notificationText = typed?.notificationLabel ?: "You have a new message",
                        pushNotification = typed?.pushesToRecipient ?: true,
                        previousMessageUniqueId = null,
                        payloadBundle = own,
                        dataType = forwardedDataType,
                        keyHeader = if (reusesSourceKey) sourceFile.keyHeader.withNewIv() else KeyHeader.newRandom16(),
                    )
                } catch (e: Throwable) {
                    // Once queued, the outbox row owns the files.
                    runCatching {
                        withContext(NonCancellable) {
                            if (outboxSync.pendingUploadType(chatDrive, messageId) == null) own?.deleteStored(fileOperationsProvider)
                        }
                    }.onFailure(e::addSuppressed)
                    throw e
                }
            }
        } finally {
            if (!originalTried) media?.deleteStored(fileOperationsProvider)
        }
    }

    // The default payload is a long message's text, which the forward rebuilds from the full text.
    private suspend fun buildMediaPayloadBundle(source: HomebaseFile): PayloadBundle? =
        storedPayloadBundle(source, payloadDownloadService, payloadReader, fileOperationsProvider) { !it.keyEquals(ChatProtocol.DefaultPayloadKey) }

    suspend fun buildMessageContentAndBundle(
        preVersionedMessageData: MessageAppData,
        payloadBundle: PayloadBundle?,
        fileOperationsProvider: FileOperationsProvider
    ): MessageBuildResult {

        val messageData = preVersionedMessageData.copy(
            version = ChatProtocol.MessageVersionNumberOne,
            sourceHashesJson = preVersionedMessageData.sourceHashesJson
                ?: MessageAppData.sourceHashesJson(payloadBundle?.sourceHashes.orEmpty()),
        )

        val fullJson = OdinSystemSerializer.serialize(messageData)

        if (HomebaseProtocol.fitsHeaderContent(fullJson)) {
            return MessageBuildResult(
                headerContent = fullJson,
                payloadBundle = payloadBundle
            )
        }

        val previewData = messageData.copy(
            message = JsonPrimitive(
                ChatMessageSizer.preview(messageData.getMessage())
            )
        )

        val headerContent = OdinSystemSerializer.serialize(previewData)

        val payloadBytes = ChatMessageSizer.payloadBytes(messageData)

        val tempPath = fileOperationsProvider.writeBytesToTempFile(
            bytes = payloadBytes,
            prefix = "chat_msg",
            suffix = ".json"
        )

        val payload = PayloadFile(
            key = ChatProtocol.DefaultPayloadKey,
            filePath = tempPath,
            contentType = "application/json"
        )

        val updatedBundle =
            (payloadBundle ?: PayloadBundle(emptyList(), emptyList(), emptyList()))
                .copy(payloads = payloadBundle?.payloads.orEmpty() + payload)

        return MessageBuildResult(
            headerContent = headerContent,
            payloadBundle = updatedBundle
        )
    }

}
