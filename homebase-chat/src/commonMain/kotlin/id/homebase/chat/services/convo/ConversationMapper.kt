package id.homebase.chat.services.convo

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.ConversationUiModel.Companion.updateWithLatestMessage
import id.homebase.chat.data.LastMessageHere
import id.homebase.chat.data.LastMessagePreview
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.data.asLastMessage
import id.homebase.chat.data.correctedBy
import id.homebase.chat.data.previewToStore
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.mapToMessageData
import id.homebase.core.avatars.ConversationAvatarModel
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.util.initials
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Maps raw [HomebaseFile] conversation records into [ConversationUiModel]s.
 *
 * The mapper is split into two layers that mirror the cold-load pipeline
 * in [ConversationStream]:
 *
 *   MANDATORY — [mapToBasic] produces the minimum viable row that the UI
 *   can render. No DB calls, no fan-out. Safe to call in the fast first-
 *   paint path.
 *
 *   ENRICHMENT — [applyLastMessage] and [applyAdmins] are pure patchers
 *   that upgrade an already-basic row with optional data. They never
 *   fail-fatal (applyLastMessage returns the input on a bad message).
 *
 * [mapToConversationUi] composes all three for the incremental-update and
 * single-row paths that want a fully-enriched row in one call.
 */
class ConversationMapper(
    private val credentialsManager: CredentialsManager,
    private val dbm: DatabaseManager,
) {

    private val logger = Logger.withTag("ConversationMapper")
    private val groupChanges = GroupChangesReader(credentialsManager, dbm)

    /**
     * MANDATORY — basic conversation row required to render the list.
     *
     * Populates identity, title, participants, avatar model, membership
     * state (Active/Left/Archived/Removed/…), and resolves
     * `latestMessageTimestamp` from the persisted localAppData sort key
     * (written by the lastRead writeback), falling back to `metadata.created`
     * so freshly-created or never-stamped threads still sort by recency.
     *
     * Explicitly does NOT populate:
     *   - `newestMessage` (only `storedPreview`, what the file kept of the last one)
     *   - `unreadCount` (default 0)
     *
     * Do not add DB calls, network calls, or per-row fan-out to this
     * method — anything optional belongs in an `applyX` patcher called
     * from an enrichment pass. This is the fast first-paint path; every
     * added cost here delays tap-to-render latency on cold start.
     *
     * @param loaded The group with its other files, which the caller reads; without them it's as this file says.
     */
    suspend fun mapToBasic(conversationFile: HomebaseFile, loaded: LoadedGroup? = null): ConversationUiModel {
        val startedAt = Clock.System.now().toEpochMilliseconds()
        val rowId = conversationFile.fileMetadata.appData.uniqueId
        try {
            return try {
                val domain = credentialsManager.requireActiveDomain()
                val metadata = conversationFile.fileMetadata
                val appData = metadata.appData

                if (appData.fileType != ChatProtocol.ConversationFileType) {
                    throw IllegalArgumentException("Not a conversation file")
                }

                val conversationId = appData.uniqueId ?: error("Missing uniqueId")

                val isDeleted = conversationFile.isSoftDeleted()

                if (isDeleted) {
                    return mapDeletedConversation(conversationFile, domain)
                }

                val conversationData =
                    OdinSystemSerializer.deserialize<ConversationAppDataJson>(
                        appData.content ?: error("Conversation appData missing")
                    )

                val localAppData =
                    metadata.localAppData?.content?.let {
                        OdinSystemSerializer.deserialize<ConversationLocalAppDataJson>(it)
                    }

                val rawRecipients = conversationData.recipients
                val isGroup = conversationFile.isTaggedGroup()
                val recipients = rawRecipients.filterNotNull().distinct()
                val group = if (isGroup || recipients.size > 2) loaded?.state ?: groupIn(conversationFile, domain) else null
                val participants = group?.members?.toList() ?: recipients
                // Everyone in the file may have left the group since; a file that names nobody is broken.
                require(participants.isNotEmpty() || isGroup && recipients.isNotEmpty()) { "Conversation has no valid participants" }

                val isLegacyGroup = !isGroup && participants.size > 2
                val isAnyGroup = isGroup || isLegacyGroup

                // ---- DEBUG instrumentation ----
                // PARTICIPANT-LIST TRACE — log every group's participant list each time it is
                // mapped. If a member is missing in the UI, the diff between this and the
                // ParticipantsAudit lines from createConversation/writeConversationFile/
                // updateConversationInternal pinpoints exactly which step lost it.
                //
                // The unconditional READ Logger.d below is COMMENTED OUT — it fires for every
                // group on every cold load and on every recoverConversation reload, which
                // floods the log (80+ lines per cold start). Re-enable when actively chasing
                // a member-drop bug. The null / dup warnings stay on because they only fire
                // when there's actually something to flag.
                if (isAnyGroup) {
                    val nullCount = rawRecipients.count { it == null }
                    @Suppress("UNUSED_VARIABLE")
                    val rawSize = rawRecipients.size
                    val droppedDistinct = rawRecipients.filterNotNull().let { it.size - it.distinct().size }
                    // Logger.d(tag = "ParticipantsAudit") {
                    //     "ConversationMapper.mapToBasic READ for $conversationId: " +
                    //         "rawRecipients.size=$rawSize nullCount=$nullCount distinctDropped=$droppedDistinct " +
                    //         "final.size=${participants.size} domains=[${participants.joinToString(",") { it.domainName }}] " +
                    //         "isGroup=$isGroup isLegacyGroup=$isLegacyGroup versionTag=${metadata.versionTag}"
                    // }
                    if (nullCount > 0) {
                        Logger.w(tag = "ParticipantsAudit") {
                            "ConversationMapper.mapToBasic for $conversationId: $nullCount null entries in recipients — " +
                                "deserializer produced nulls (corrupt content or schema drift)"
                        }
                    }
                    if (droppedDistinct > 0) {
                        Logger.w(tag = "ParticipantsAudit") {
                            "ConversationMapper.mapToBasic for $conversationId: $droppedDistinct duplicate entries in stored recipients — " +
                                "the stored file has duplicates; investigate writers (createConversation/updateConversationInternal/recoverConversation)"
                        }
                    }
                }
                // ---- end DEBUG ----

                val title =
                    if (conversationId == ChatProtocol.ConversationWithYourselfId) {
                        "" // Display name resolved via string resource at UI layer
                    } else if (isAnyGroup) {
                        // Leave blank when no explicit title; the UI layer builds a fallback from
                        // resolved contact names (EnrichedConversationUiModel). Building it here
                        // would bake in raw domain names, bypassing contact resolution.
                        group?.name?.takeIf { it.isNotBlank() } ?: ""
                    } else {
                        val other = participants.first { it != domain }
                        other.domainName
                    }

                val avatarModel = buildConversationAvatarModel(
                    conversationFile,
                    participants,
                    domain,
                    conversationId,
                    isAnyGroup
                )

                val localTags = metadata.localAppData?.tags ?: emptyList()
                val isArchivedByTag = localTags.contains(ChatProtocol.ConversationArchivedTag)
                val isLeftByTag = localTags.contains(ChatProtocol.ConversationLeftTag)
                val isPinnedByTag = localTags.contains(ChatProtocol.ConversationPinnedTag)

                val conversationState = when {
                    // Legacy groups have no protocol to update the participants list, so
                    // `participants.contains(domain)` after LeftTag does NOT mean "someone
                    // re-added me" — the list literally cannot change. Treat any LeftTag
                    // on a legacy group as Left, regardless of participants. Without this
                    // exemption, the user sees a spurious "You were re-added to this group"
                    // immediately after leaving a legacy group.
                    isLeftByTag && !isLegacyGroup && participants.contains(domain) -> ConversationState.RejoinPending
                    isLeftByTag -> ConversationState.Left
                    isAnyGroup && !participants.contains(domain) -> ConversationState.Removed
                    isArchivedByTag -> ConversationState.Archived
                    else -> ConversationState.Active
                }

                val exitedAt = if (conversationState == ConversationState.Left
                    || conversationState == ConversationState.Removed
                ) {
                    // lastExitedAt: for an old-style group, or one left before its changes were kept.
                    (loaded?.outSince(domain) ?: localAppData?.lastExitedAt)?.toInstant()
                } else null

                ConversationUiModel(
                    id = conversationId,
                    name = title,
                    storedPreview = localAppData?.lastMessagePreview,
                    // Apps used to save the time the conversation was made for one without messages.
                    hasHadMessages = localAppData?.latestMessageTimestamp.let { it != null && it != metadata.created },
                    // Sort key for the list. Prefer the persisted last-message time
                    // (rides along with the lastRead writeback in localAppData) so the
                    // basic / post-sync list lands in last-message order without waiting
                    // for the enrich JOIN. Fall back to file creation for never-stamped
                    // or message-less threads so a freshly-created thread (e.g. one
                    // started alongside a connection request, before any messages have
                    // flowed) still sorts by recency. applyLastMessage overwrites this
                    // once the real last message is loaded.
                    latestMessageTimestamp = localAppData?.latestMessageTimestamp?.toInstant()
                        ?: metadata.created.toInstant(),
                    unreadCount = 0,
                    avatarTiny = appData.previewThumbnail,
                    avatarInitials = "",
                    participants = participants,
                    isPinned = isPinnedByTag,
                    copiesMomentsToPhotos = ChatProtocol.ConversationMomentsNotCopiedTag !in localTags,
                    lastRead = localAppData?.lastReadTime?.toInstant()
                        ?: UnixTimeUtc(0).toInstant(),
                    avatarModel = avatarModel,
                    admins = group?.admins.orEmpty(),
                    draft = localAppData?.draft,
                    momentsSeenUpTo = localAppData?.momentsSeenUpTo?.toInstant(),
                    conversationState = conversationState,
                    isGroup = isGroup,
                    isLegacyGroup = isLegacyGroup,
                    exitedAt = exitedAt,
                    archivedAt = if (conversationState == ConversationState.Archived) {
                        localAppData?.archivedAt?.toInstant()
                    } else null,
                    fileUpdated = metadata.updated.toInstant(),
                    fileCreated = metadata.created.toInstant(),
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Cooperative cancellation — never an indictment of file content.
                throw e
            } catch (e: Exception) {
                // Content / validation failure — malformed JSON, missing
                // uniqueId, empty participants list, schema drift, etc.
                // This IS what the recovery path is for: surface as
                // ConversationState.Invalid so [recoverConversation] can
                // replace the broken local row with a placeholder and
                // re-sync the real file from the server.
                //
                // NOTE: `Error` subclasses (NoClassDefFoundError, LinkageError,
                // OutOfMemoryError, …) are NOT caught here — they're JVM /
                // environment problems, not file-content problems, and we
                // must not treat them as "this conversation is corrupt" or
                // we'll mass-overwrite real conv-files with placeholders
                // when, say, a class is missing at runtime. Those propagate
                // out to [ConversationStream.loadBasicConversations], which
                // catches them per row and skips (leaving the file on disk
                // untouched).
                logger.e(e) {
                    "FAILED map | fileId=${conversationFile.fileId}"
                }
                ConversationUiModel(
                    id = conversationFile.fileMetadata.appData.uniqueId ?: Uuid.random(),
                    name = "",
                    latestMessageTimestamp = UnixTimeUtc(0).toInstant(),
                    unreadCount = 0,
                    avatarInitials = "",
                    avatarTiny = null,
                    participants = emptyList(),
                    lastRead = UnixTimeUtc(0).toInstant(),
                    avatarModel = ConversationAvatarModel(type = ConversationAvatarModel.Type.GroupFallback),
                    admins = emptySet(),
                    conversationState = ConversationState.Invalid,
                    isGroup = false,
                    fileUpdated = conversationFile.fileMetadata.updated.toInstant(),
                    fileCreated = conversationFile.fileMetadata.created.toInstant(),
                )
            }
        } finally {
            val elapsed = Clock.System.now().toEpochMilliseconds() - startedAt
            if (elapsed > 20) {
                Logger.w(tag = "ConvListPerf") {
                    "mapToBasic slow row=$rowId in ${elapsed}ms"
                }
            }
        }
    }

    /**
     * ENRICHMENT — patches `newestMessage` and `latestMessageTimestamp`
     * on an already-basic row.
     *
     * Returns the input unchanged if the last-message file fails to map
     * (corrupt payload, decryption failure, …). Never throws.
     *
     * This is a per-row patcher; callers in [ConversationStream] invoke
     * it in a loop over rows from `selectAllConversationPlusLastMessage`.
     */
    /**
     * @param sqlUserDateMs Authoritative `DriveMainIndex.userDate` for the
     *   message row. When provided, drives the conversation's
     *   `latestMessageTimestamp` directly rather than the clamped
     *   `MessageUiModel.userDate`. Pass `null` only when no SQL row exists yet
     *   for the message (which essentially never happens — by the time
     *   `applyLastMessage` runs, the message has been ingested into
     *   `DriveMainIndex`). Use [HomebaseFile.sqlUserDateMs] to derive it
     *   from a freshly-received file when there's no SQL projection at hand.
     */
    suspend fun applyLastMessage(
        ui: ConversationUiModel,
        lastMsgFile: HomebaseFile,
        domain: OdinId,
        sqlUserDateMs: Long? = null,
    ): ConversationUiModel {
        val msg = mapToMessageData(lastMsgFile, credentialsManager) ?: return ui
        return ui.updateWithLatestMessage(
            msg,
            domain,
            latestTimestampOverrideMs = sqlUserDateMs,
        )
    }

    /**
     * COMPOSED — maps a conversation file, with the group's other files and an optional
     * last message, in one pass. For incremental updates ([ConversationStream] BatchReceived
     * handling) and single-row loads ([ConversationStream.loadConversation]); the cold-load
     * pipeline composes the steps itself so each can emit its own StateFlow update.
     */
    suspend fun mapToConversationUi(
        conversationFile: HomebaseFile,
        lastMsg: HomebaseFile?,
    ): ConversationUiModel {
        val group = conversationFile.fileMetadata.appData.uniqueId?.takeIf { conversationFile.isTaggedGroup() }
            ?.let { groupChanges.load(it, conversationFile) }
        val basic = mapToBasic(conversationFile, group)
        if (basic.conversationState.isPlaceholder || lastMsg == null) return basic

        return applyLastMessage(basic, lastMsg, credentialsManager.requireActiveDomain(), sqlUserDateMs = lastMsg.sqlUserDateMs())
    }

    /** One conversation loaded on its own, outside the list pipeline, with its last message: what the file has of it can lag. */
    suspend fun mapLoadedConversation(conversationFile: HomebaseFile): ConversationUiModel {
        val ui = mapToConversationUi(conversationFile, null)
        val identityId = credentialsManager.requireActiveCredentials().getIdentityId()
        val (message, sentMs) = dbm.chatReadCount.selectLastMessage(identityId, ui.id, ui.shownUntilMs) ?: return ui
        val timed = ui.copy(
            latestMessageTimestamp = maxOf(ui.latestMessageTimestamp, Instant.fromEpochMilliseconds(sentMs)),
            hasHadMessages = true,
        )
        // A deleted note to self is no last message; the list pipeline finds the one before it.
        if (ui.conversationState.isPlaceholder || message == null || (ui.isWithSelf && message.isSoftDeleted())) return timed
        return applyLastMessage(timed, message, credentialsManager.requireActiveDomain(), sqlUserDateMs = sentMs)
    }

    /** What the conversation file is to have in place of [inFile], by the messages on this device now. */
    suspend fun previewToStore(conversation: ConversationUiModel, inFile: LastMessagePreview?): LastMessagePreview? {
        val domain = credentialsManager.requireActiveDomain()
        val stored = inFile?.takeIf { conversation.shows(it.at) }?.let {
            val message = messageSentAt(conversation.id, it.at) ?: return@let it
            if (message.leavesNoTrace) null else it.correctedBy(message.asLastMessage(it.at, domain))
        }
        return previewToStore(stored, lastMessageHere(conversation), conversation.lastRead)
    }

    suspend fun lastMessageHere(conversation: ConversationUiModel): LastMessageHere? {
        val identityId = credentialsManager.requireActiveCredentials().getIdentityId()
        val newest = if (conversation.isWithSelf) dbm.chatReadCount.selectLastActiveMessage(identityId, conversation.id)
        else dbm.chatReadCount.selectLastMessage(identityId, conversation.id, conversation.shownUntilMs)
        return newest?.first?.let { mapToMessageData(it, credentialsManager) }
            ?.asLastMessage(UnixTimeUtc(newest.second), credentialsManager.requireActiveDomain())
    }

    suspend fun messageSentAt(conversationId: Uuid, at: UnixTimeUtc): MessageUiModel? =
        dbm.chatReadCount.selectMessageSentAt(credentialsManager.requireActiveCredentials().getIdentityId(), conversationId, at.milliseconds)
            ?.let { mapToMessageData(it, credentialsManager) }

    private fun mapDeletedConversation(
        conversationFile: HomebaseFile,
        domain: OdinId,
    ): ConversationUiModel {
        val metadata = conversationFile.fileMetadata
        val appData = metadata.appData

        return ConversationUiModel(
            id = appData.uniqueId ?: error("Missing uniqueId"),
            name = "Deleted conversation",
            latestMessageTimestamp = metadata.created.toInstant(),
            unreadCount = 0,
            avatarTiny = appData.previewThumbnail,
            avatarInitials = "",
            participants = emptyList(),
            lastRead = UnixTimeUtc(0).toInstant(),
            avatarModel = ConversationAvatarModel(type = ConversationAvatarModel.Type.GroupFallback),
            admins = setOf(domain),
            conversationState = ConversationState.Deleted,
            isGroup = conversationFile.isTaggedGroup(),
            deletedAt = conversationFile.deletedSince().toInstant(),
            fileUpdated = metadata.updated.toInstant(),
            fileCreated = metadata.created.toInstant(),
        )
    }

    private suspend fun buildConversationAvatarModel(
        conversation: HomebaseFile,
        participants: List<OdinId>,
        domain: OdinId,
        conversationId: Uuid,
        isAnyGroup: Boolean
    ): ConversationAvatarModel {

        val metadata = conversation.fileMetadata
        val appData = metadata.appData

        val imagePayload =
            metadata.payloads?.firstOrNull { it.key == ChatProtocol.ConversationImageKey }

        if (imagePayload != null) {

            val imageData =
                HomebaseImageData.from(
                    driveId = chatTargetDrive.alias,
                    fileId = conversation.fileId,
                    descriptor = imagePayload,
                    isEncrypted = conversation.serverFileIsEncrypted,
                    previewThumbnail = imagePayload.previewThumbnail?.toEmbeddedThumb()
                        ?: appData.previewThumbnail,
                    keyHeader =
                        KeyHeader(
                            iv = (imagePayload.iv ?: error("encrypted payload requires key header")).bytes,
                            aesKey = conversation.keyHeader.aesKey
                        ),
                    availableThumbSizes = emptyList(),
                )

            return ConversationAvatarModel(
                type = ConversationAvatarModel.Type.ConversationImage,
                imageData = imageData
            )
        }

        if (conversationId == ChatProtocol.ConversationWithYourselfId) {
            return ConversationAvatarModel(
                odinId = domain,
                type = ConversationAvatarModel.Type.Owner
            )
        }

        val others = participants.filter { it != domain }

        // Any group (tagged or legacy) gets the group avatar, even at 2 participants.
        // Otherwise a 2-person group would be indistinguishable from a 1:1 with the same
        // person — both in title and avatar.
        if (!isAnyGroup && others.size == 1) {
            val other = others.first()
            return ConversationAvatarModel(
                type = ConversationAvatarModel.Type.Connection,
                odinId = other,
                initials = other.domainName.initials()
            )
        }

        return ConversationAvatarModel(type = ConversationAvatarModel.Type.GroupFallback)
    }
}
