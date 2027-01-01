package id.homebase.chat.services.outbox

import id.homebase.api.chat.groupAdminFileUniqueId
import id.homebase.api.serialization.Base64Bytes
import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.files.LocalAppMetadata
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ReactionEntry
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.files.reactions.SetReactionsOutboxRequest
import id.homebase.api.client.drives.files.reactions.ToggleReactionResultType
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.database.CancelOutcome
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.EnqueueResult
import id.homebase.api.sync.database.enqueued
import id.homebase.api.client.drives.files.DeleteLocalFilesByFileIdRequest
import id.homebase.api.client.drives.files.reactions.ToggleReactionOutboxRequest
import kotlinx.coroutines.CancellationException
import id.homebase.api.client.drives.upload.UpdateLocalAppdataContentOutboxRequest
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.common.OdinId
import id.homebase.chat.data.LastMessagePreview
import id.homebase.chat.services.ChatProtocol
import id.homebase.api.sync.database.TombstoneRetention
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import id.homebase.chat.services.convo.ConversationAppDataJson
import id.homebase.chat.services.convo.ConversationLocalAppDataJson
import id.homebase.chat.services.convo.conversationLocalAppData
import id.homebase.chat.services.convo.deletedSince
import id.homebase.chat.services.convo.isDeletedWithTexts
import id.homebase.chat.services.convo.withDraftLww
import kotlin.uuid.Uuid
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// versionTag == null marks a local-only placeholder: the server has no such file to update.
internal val HomebaseFile.isLocalOnlyPlaceholder: Boolean get() = fileMetadata.versionTag == null

// The server takes 4096 characters: this many bytes encrypted, in base64.
internal const val MAX_LOCAL_APP_DATA_BYTES = 3071

class OptimisticWriter(
    private val credentialsManager: CredentialsManager,
    private val dbm: DatabaseManager,
    private val eventBus: EventBus,
    private val outboxSync: OutboxSync,
    private val localAppDataLocks: LocalAppDataLocks = LocalAppDataLocks(),
) {
    companion object {
        private const val TAG = "OptimisticWriter"
    }

    private val fileProcessor: MainIndexMetaHelpers.HomebaseFileProcessor =
        MainIndexMetaHelpers.HomebaseFileProcessor(dbm)

    // Per-message lock guarding the read-modify-write inside writeReactionToggle and setReactions.
    // Without this, rapid taps on the bottom sheet have all five coroutines
    // read the same starting state, each compute "remove my one", and last-
    // writer-wins clobbers most of the removes. Per-(driveId, uniqueId) so
    // toggles on different messages don't queue against each other.
    private val reactionToggleLocks = mutableMapOf<Pair<Uuid, Uuid>, Mutex>()
    private val reactionToggleLocksGuard = Mutex()
    private val loggedLocalOnlySkips = mutableSetOf<Uuid>()
    private val localOnlySkipLock = Mutex()

    private suspend fun reactionLockFor(driveId: Uuid, uniqueId: Uuid): Mutex =
        reactionToggleLocksGuard.withLock {
            reactionToggleLocks.getOrPut(driveId to uniqueId) { Mutex() }
        }

    /**
     * @param fileId the optimistic (client-minted) fileId for the local record.
     *   Returned so the send path can key per-file side effects (e.g. seeding
     *   the payload cache) to the same id the local record carries until the
     *   server-assigned file syncs back.
     */
    suspend fun writeNewFile(
        driveId: Uuid,
        keyHeader: KeyHeader,
        unecryptedMetadata: UploadFileMetadata,
        originalRecipientCount: Int,
        fileSystemType: FileSystemType,
        payloadDescriptors: List<PayloadDescriptor>? = null,
        fileId: Uuid = Uuid.random(),
        created: UnixTimeUtc = UnixTimeUtc.now(),
        localAppData: LocalAppMetadata? = null,
    ): Uuid {

        val credentials = credentialsManager.requireActiveCredentials()
        val domain = credentials.domain

        val file = HomebaseFile(
            fileId = fileId,
            driveId = driveId,
            serverFileIsEncrypted = unecryptedMetadata.isEncrypted,
            fileState = FileState.Active,
            fileSystemType = fileSystemType,
            keyHeader = keyHeader,
            fileMetadata = FileMetadata(
                appData = AppFileMetaData(
                    uniqueId = unecryptedMetadata.appData.uniqueId,
                    tags = unecryptedMetadata.appData.tags,
                    fileType = unecryptedMetadata.appData.fileType,
                    dataType = unecryptedMetadata.appData.dataType,
                    groupId = unecryptedMetadata.appData.groupId,
                    userDate = unecryptedMetadata.appData.userDate,
                    content = unecryptedMetadata.appData.content,
                    previewThumbnail = unecryptedMetadata.appData.previewThumbnail,
                    archivalStatus = unecryptedMetadata.appData.archivalStatus
                ),
                localAppData = localAppData?.let {
                    it.copy(tags = (it.tags.orEmpty() + ChatProtocol.isPendingSendTag).distinct(), versionTag = null)
                } ?: LocalAppMetadata(tags = listOf(ChatProtocol.isPendingSendTag)),
                created = created,
                updated = UnixTimeUtc.ZeroTime,
                isEncrypted = unecryptedMetadata.isEncrypted,
                senderOdinId = domain,
                originalAuthor = domain,
                versionTag = null,
                payloads = payloadDescriptors,
                referencedFile = unecryptedMetadata.referencedFile,
            ),
            serverMetadata = ServerMetadata(
                accessControlList = unecryptedMetadata.accessControlList ?: AccessControlList(
                    requiredSecurityGroup = "Owner"
                ),
                allowDistribution = unecryptedMetadata.allowDistribution,
                fileSystemType = fileSystemType,
                fileByteCount = 100,
                originalRecipientCount = originalRecipientCount,
                transferHistory = null
            ),
            priority = 100,
            fileByteCount = 100,
        )

        val batch = listOf(file)
        try {
            fileProcessor.baseUpsertEntryZapZap(
                identityId = credentials.getIdentityId(),
                driveId = driveId,
                fileHeaders = batch,
                cursor = null
            )

            eventBus.emit(
                BackendEvent.DataEvent.BatchReceived(
                    driveId = driveId,
                    batchData = batch,
                )
            )

        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Optimistic insert failed for uniqueId=${unecryptedMetadata.appData.uniqueId} groupId=${unecryptedMetadata.appData.groupId}" }
            throw e
        }

        return fileId
    }

    /**
     * Persist a local-only conversation-file placeholder for a conversation
     * that needs to surface in the UI before (or instead of) a real server
     * file. Live callers:
     *   - [id.homebase.chat.services.convo.ConversationService.recoverConversation]:
     *     explicit local recovery (e.g. orphan-branch fallback when a message
     *     arrived for a conversation whose definition file never synced).
     *
     * Strictly local: no `outboxSync.tryEnqueue`, no server distribution,
     * no `isPendingSendTag`. The row exists only so the conversation
     * survives an app restart — without it, the orphan's messages would
     * be stranded in DriveMainIndex with no UI surface.
     *
     * The `updated` field is deliberately set to [UnixTimeUtc.ZeroTime].
     * DriveMainIndex's upsert guard at DriveMainIndex.sq:68
     * (`WHERE excluded.modified > DriveMainIndex.modified`) only allows
     * an incoming row to replace an existing one when its modified is
     * strictly greater. Any non-zero server-side `modified` passes that
     * guard cleanly, so when a peer eventually creates the real
     * conversation file and we sync it down, the placeholder is replaced
     * in place (same uniqueId, new fileId/keyHeader/versionTag). A
     * non-zero `updated` here would silently block the real file and
     * make the "Conversation missing..." placeholder permanent.
     */
    suspend fun writeLocalOnlyConversationPlaceholder(
        driveId: Uuid,
        conversationId: Uuid,
        participants: List<OdinId>,
        isGroup: Boolean,
        title: String = "",
    ) {
        val credentials = credentialsManager.requireActiveCredentials()
        val domain = credentials.domain
        val created = UnixTimeUtc.now()

        val content = ConversationAppDataJson(
            title = title,
            recipients = participants,
            version = 1,
        )

        val file = HomebaseFile(
            fileId = Uuid.random(),
            driveId = driveId,
            serverFileIsEncrypted = true,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            keyHeader = KeyHeader.newRandom16(),
            fileMetadata = FileMetadata(
                appData = AppFileMetaData(
                    uniqueId = conversationId,
                    tags = if (isGroup) listOf(ChatProtocol.ConversationGroupTag) else null,
                    fileType = ChatProtocol.ConversationFileType,
                    dataType = 0,
                    groupId = conversationId,
                    userDate = null,
                    content = OdinSystemSerializer.serialize(content),
                    previewThumbnail = null,
                    archivalStatus = null,
                ),
                localAppData = LocalAppMetadata(
                    tags = emptyList(),
                ),
                created = created,
                updated = UnixTimeUtc.ZeroTime,
                isEncrypted = true,
                senderOdinId = domain,
                originalAuthor = domain,
                versionTag = null,
                payloads = null,
            ),
            serverMetadata = ServerMetadata(
                accessControlList = AccessControlList(
                    requiredSecurityGroup = "Owner"
                ),
                allowDistribution = true,
                fileSystemType = FileSystemType.Standard,
                fileByteCount = 100,
                originalRecipientCount = participants.size,
                transferHistory = null,
            ),
            priority = 100,
            fileByteCount = 100,
        )

        try {
            fileProcessor.baseUpsertEntryZapZap(
                identityId = credentials.getIdentityId(),
                driveId = driveId,
                fileHeaders = listOf(file),
                cursor = null,
            )
            Logger.d(tag = TAG) {
                "writeLocalOnlyConversationPlaceholder: persisted uniqueId=$conversationId " +
                        "driveId=$driveId participants=${participants.size} isGroup=$isGroup"
            }
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) {
                "writeLocalOnlyConversationPlaceholder FAILED for uniqueId=$conversationId"
            }
            throw e
        }
    }

    /**
     * Persist a local-only admin-file placeholder for a group whose admin file
     * is missing or broken. Counterpart to [writeLocalOnlyConversationPlaceholder]
     * for the group's admin file.
     *
     * Used by the receive-side heal handler when the incoming heal message
     * carries `canonicalAdmins`. Strictly local: no outbox enqueue, no
     * `isPendingSendTag`. The row exists so the canonical admin
     * set can be read immediately, instead of falling back to `originalAuthor`.
     *
     * The placeholder uses the canonical [adminUniqueId] derived from the
     * conversation id (`groupAdminFileUniqueId`) so a future peer
     * push of the real admin file replaces the placeholder by uniqueId.
     *
     * `versionTag = null` and `updated = ZeroTime` for the same reason as
     * [writeLocalOnlyConversationPlaceholder]: any non-zero `modified` here
     * would block the real file's upsert via DriveMainIndex.sq:68.
     */
    suspend fun writeLocalOnlyAdminPlaceholder(
        driveId: Uuid,
        conversationId: Uuid,
        admins: List<OdinId>,
    ) {
        val credentials = credentialsManager.requireActiveCredentials()
        val domain = credentials.domain
        val created = UnixTimeUtc.now()
        val adminUniqueId = groupAdminFileUniqueId(conversationId)
        val content = OdinSystemSerializer.serialize(
            id.homebase.chat.services.convo.ConversationAdminInfo(admins = admins)
        )

        val file = HomebaseFile(
            fileId = Uuid.random(),
            driveId = driveId,
            serverFileIsEncrypted = true,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            keyHeader = KeyHeader.newRandom16(),
            fileMetadata = FileMetadata(
                appData = AppFileMetaData(
                    uniqueId = adminUniqueId,
                    tags = null,
                    fileType = ChatProtocol.ConversationAdminFileType,
                    dataType = 0,
                    groupId = conversationId,
                    userDate = null,
                    content = content,
                    previewThumbnail = null,
                    archivalStatus = null,
                ),
                localAppData = LocalAppMetadata(
                    tags = emptyList(),
                ),
                created = created,
                updated = UnixTimeUtc.ZeroTime,
                isEncrypted = true,
                senderOdinId = domain,
                originalAuthor = domain,
                versionTag = null,
                payloads = null,
            ),
            serverMetadata = ServerMetadata(
                accessControlList = AccessControlList(
                    requiredSecurityGroup = "Owner"
                ),
                allowDistribution = true,
                fileSystemType = FileSystemType.Standard,
                fileByteCount = 100,
                originalRecipientCount = admins.size,
                transferHistory = null,
            ),
            priority = 100,
            fileByteCount = 100,
        )

        try {
            fileProcessor.baseUpsertEntryZapZap(
                identityId = credentials.getIdentityId(),
                driveId = driveId,
                fileHeaders = listOf(file),
                cursor = null,
            )
            Logger.i(tag = TAG) {
                "writeLocalOnlyAdminPlaceholder: persisted adminUniqueId=$adminUniqueId " +
                        "conversationId=$conversationId driveId=$driveId admins(${admins.size})=${admins.map { it.domainName }} fileId=${file.fileId}"
            }
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) {
                "writeLocalOnlyAdminPlaceholder FAILED for adminUniqueId=$adminUniqueId conversationId=$conversationId"
            }
            throw e
        }
    }

    suspend fun writeUpdate(
        driveId: Uuid,
        keyHeader: KeyHeader,
        unecryptedMetadata: UploadFileMetadata,
        payloadDescriptors: List<PayloadDescriptor>? = null,
    ) {

        val credentials = credentialsManager.requireActiveCredentials()
        val uid = unecryptedMetadata.appData.uniqueId
            ?: throw IllegalStateException("missing unique id")

        val existingFile = dbm.driveMainIndex.selectHomebaseFileByUnique(
            credentials.getIdentityId(), driveId, uid
        ) ?: throw IllegalStateException("no file by uid")

        val lastModified = existingFile.optimisticStamp()

        val existing = existingFile.fileMetadata.localAppData
        val existingTags = existing?.tags.orEmpty()

        // Skip re-adding when present: a stuck pending row would otherwise produce
        // a duplicate that violates DriveLocalTagIndex's UNIQUE constraint.
        val newLocalAppData = existing?.copy(
            tags = if (ChatProtocol.isPendingSendTag in existingTags) existingTags
                   else existingTags + ChatProtocol.isPendingSendTag
        ) ?: LocalAppMetadata(
            tags = listOf(ChatProtocol.isPendingSendTag)
        )

        val file = existingFile.copy(
            keyHeader = keyHeader,
            fileMetadata = existingFile.fileMetadata.copy(
                appData = AppFileMetaData(
                    uniqueId = unecryptedMetadata.appData.uniqueId,
                    tags = unecryptedMetadata.appData.tags,
                    fileType = unecryptedMetadata.appData.fileType,
                    dataType = unecryptedMetadata.appData.dataType,
                    groupId = unecryptedMetadata.appData.groupId,
                    userDate = unecryptedMetadata.appData.userDate,
                    content = unecryptedMetadata.appData.content,
                    previewThumbnail = unecryptedMetadata.appData.previewThumbnail,
                    archivalStatus = unecryptedMetadata.appData.archivalStatus
                ),
                localAppData = newLocalAppData,
                updated = lastModified,
                // Null preserves the existing payloads (description-only edits).
                // Non-null replaces them — used by the moments "placeholder → real"
                // promotion where the first write had no payloads and the second
                // installs the real encrypted set after thumbnail/encrypt finishes.
                payloads = payloadDescriptors ?: existingFile.fileMetadata.payloads,
            ),
            serverMetadata = ServerMetadata(
                accessControlList = unecryptedMetadata.accessControlList ?: AccessControlList(
                    requiredSecurityGroup = "Owner"
                ),
                allowDistribution = unecryptedMetadata.allowDistribution,
                fileByteCount = 100, // not sure how to handle this here
            ),
            priority = 100,
            fileByteCount = 100 // not sure how to handle this here
        )

        try {

            val batch = listOf(file)
            fileProcessor.baseUpsertEntryZapZap(
                identityId = credentials.getIdentityId(),
                driveId = driveId,
                fileHeaders = batch,
                cursor = null
            )

            eventBus.emit(
                BackendEvent.DataEvent.BatchReceived(
                    driveId = driveId,
                    batchData = batch,
                )
            )

        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Optimistic update failed for uniqueId=${unecryptedMetadata.appData.uniqueId}" }
            throw e
        }
    }

    /**
     * Removes a still-pending optimistic file from the local DB **and cancels its
     * queued outbox send**. Call when a pending message must not ship — a failed
     * send rollback, or the user deleting a message before it left the device.
     *
     * The local file and its outbox row share the same uniqueId; dropping the
     * file without cancelling the row would still upload the message we just
     * removed (the "deleted message still gets sent" bug). Only acts while the
     * file is still pending (`isPendingSendTag`) — a no-op once the send confirms.
     *
     * Returns true when the local file was removed. Returns false without
     * touching anything when the file isn't pending, or when the outbox row is
     * **in flight**: a checked-out row's upload can't be stopped by deleting the
     * row, so removing the local file would only create a ghost — the upload
     * completes and the next sync resurrects the "removed" message.
     */
    suspend fun removeOptimisticFile(driveId: Uuid, uniqueId: Uuid): Boolean {
        val credentials = credentialsManager.requireActiveCredentials()

        val file = dbm.driveMainIndex.selectHomebaseFileByUnique(
            credentials.getIdentityId(), driveId, uniqueId
        ) ?: return false

        // Only remove files that are still pending — if the outbox already sent the message
        // the isPendingSendTag will have been removed, and we must not delete it.
        val isPending = file.fileMetadata.localAppData?.tags
            ?.contains(ChatProtocol.isPendingSendTag) == true
        if (!isPending) return false

        try {
            // Cancel the queued send FIRST. The create/edit row is keyed by this
            // uniqueId; leaving it would re-upload the file we're about to drop.
            // Ordered before the local delete so a failure can't leave a message
            // that's gone locally but still queued to send. InFlight aborts the
            // removal — see KDoc.
            if (outboxSync.cancelPending(driveId, uniqueId) is CancelOutcome.InFlight) {
                Logger.w(tag = TAG) {
                    "removeOptimisticFile: outbox row for uniqueId=$uniqueId is in flight — keeping local file"
                }
                return false
            }
            fileProcessor.deleteEntryDriveMainIndex(
                identityId = credentials.getIdentityId(),
                driveId = driveId,
                fileId = file.fileId
            )
            eventBus.emit(
                BackendEvent.OutboxEvent.OptimisticRollback(
                    driveId = driveId,
                    uniqueId = uniqueId,
                    groupId = file.fileMetadata.appData.groupId,
                )
            )
            return true
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Optimistic remove failed for uniqueId=$uniqueId" }
            return false
        }
    }

    /**
     * Soft-deletes a file: queues the server delete, then marks the local row deleted
     * and emits BatchReceived so the UI shows it before the outbox round-trip. The
     * enqueue is the gate — a refused enqueue leaves the row untouched, so there is
     * never a local mutation the server will not learn about. Once queued, a failing
     * local write is non-fatal: the outbox delivers and sync brings the row back.
     */
    suspend fun deleteFile(
        driveId: Uuid,
        uniqueId: Uuid,
        recipients: List<OdinId>?,
        hardDelete: Boolean = false,
        dependencyUniqueId: Uuid? = null,
        fileSystemType: FileSystemType? = null,
    ): MutationOutcome = writeDelete(driveId, uniqueId) { original ->
        outboxSync.tryEnqueue(
            request = DeleteLocalFilesByFileIdRequest(
                driveId = driveId,
                fileIds = listOf(original.fileId),
                recipients = recipients,
                hardDelete = hardDelete,
                fileSystemType = fileSystemType,
            ),
            dependencyUniqueId = dependencyUniqueId,
        )
    }

    /**
     * Local half of [deleteFile] alone, for a caller whose server delete is keyed by a
     * fileId it already holds and is already durably queued.
     */
    suspend fun writeDeleteAlreadyQueued(driveId: Uuid, uniqueId: Uuid): MutationOutcome =
        writeDelete(driveId, uniqueId, enqueue = null)

    /**
     * Toggles the caller's reaction: queues the server toggle, then updates
     * `reactionPreview` and `localAppData.localReactions` and emits BatchReceived.
     * [recipients] resolves from the pre-toggle row inside the gate, so a throw there
     * leaves the row untouched too. Runs under the per-message lock, so rapid taps
     * enqueue in the order their local toggles apply. The result type is
     * [ToggleReactionResultType.None] unless the outcome is [MutationOutcome.Queued].
     */
    suspend fun toggleReaction(
        driveId: Uuid,
        uniqueId: Uuid,
        reactionJson: String,
        recipients: suspend (original: HomebaseFile) -> List<OdinId>,
    ): Pair<ToggleReactionResultType, MutationOutcome> =
        writeReactionToggle(driveId, uniqueId, reactionJson) { original ->
            outboxSync.tryEnqueue(
                request = ToggleReactionOutboxRequest(
                    driveId = driveId,
                    fileId = original.fileId,
                    reaction = reactionJson,
                    recipients = recipients(original),
                )
            )
        }

    /**
     * Declares the caller's reaction state for one scope of a message: [remove] is deleted,
     * [add] is added, as ONE outbox row keyed by [rowKey] (see [OutboxSync.replaceEnqueue])
     * that replaces any still-pending row for the same scope. Unlike [toggleReaction] the
     * intent is fixed at tap time, so a retry cannot flip it. The local mirror only counts
     * reactions that actually change, so re-applying the same state is a no-op there too.
     */
    suspend fun setReactions(
        driveId: Uuid,
        uniqueId: Uuid,
        rowKey: Uuid,
        add: Set<String>,
        remove: Set<String>,
        dependencyUniqueId: Uuid = uniqueId,
        recipients: suspend (original: HomebaseFile) -> List<OdinId>,
    ): MutationOutcome = reactionLockFor(driveId, uniqueId).withLock {
        val credentials = credentialsManager.requireActiveCredentials()

        val existingFile = dbm.driveMainIndex.selectHomebaseFileByUnique(
            credentials.getIdentityId(), driveId, uniqueId
        )
        if (existingFile == null) {
            Logger.w(tag = TAG) { "Optimistic reaction set: no row for uniqueId=$uniqueId" }
            return@withLock MutationOutcome.NoRow
        }

        gate("reaction set", uniqueId) {
            outboxSync.replaceEnqueue(
                request = SetReactionsOutboxRequest(
                    driveId = driveId,
                    fileId = existingFile.fileId,
                    add = add.toList(),
                    remove = remove.toList(),
                    recipients = recipients(existingFile),
                ),
                uniqueId = rowKey,
                dependencyUniqueId = dependencyUniqueId,
            )
        }?.let { return@withLock it }

        val currentLocalReactions =
            existingFile.fileMetadata.localAppData?.localReactions.orEmpty()
        val actuallyRemoved = remove.filter { it in currentLocalReactions }
        val actuallyAdded = add.filter { it !in currentLocalReactions }
        val updatedLocalReactions = currentLocalReactions - actuallyRemoved.toSet() + actuallyAdded
        Logger.i(tag = TAG) {
            "Optimistic reaction set uniqueId=$uniqueId rowKey=$rowKey own before=$currentLocalReactions " +
                "after=$updatedLocalReactions"
        }

        val currentReactions =
            existingFile.fileMetadata.reactionPreview?.reactions.orEmpty().toMutableMap()
        for (reactionJson in actuallyRemoved) {
            val key = currentReactions.entries
                .firstOrNull { it.value.reactionContent == reactionJson }?.key ?: continue
            val entry = currentReactions.getValue(key)
            if (entry.count <= 1) currentReactions.remove(key)
            else currentReactions[key] = entry.copy(count = entry.count - 1)
        }
        for (reactionJson in actuallyAdded) {
            val key = currentReactions.entries
                .firstOrNull { it.value.reactionContent == reactionJson }?.key
            if (key == null) {
                currentReactions[reactionJson] = ReactionEntry(
                    key = reactionJson,
                    count = 1,
                    reactionContent = reactionJson
                )
            } else {
                val entry = currentReactions.getValue(key)
                currentReactions[key] = entry.copy(count = entry.count + 1)
            }
        }

        val updatedFile = existingFile.copy(
            fileMetadata = existingFile.fileMetadata.copy(
                updated = existingFile.optimisticStamp(),
                reactionPreview = (existingFile.fileMetadata.reactionPreview
                    ?: ReactionSummary()).copy(
                    reactions = currentReactions
                ),
                localAppData = (existingFile.fileMetadata.localAppData
                    ?: LocalAppMetadata()).copy(
                    localReactions = updatedLocalReactions
                ),
            )
        )

        try {
            upsertAndEmit(credentials.getIdentityId(), driveId, updatedFile)
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) {
                "Optimistic reaction set failed (non-fatal, already queued) for uniqueId=$uniqueId"
            }
        }
        MutationOutcome.Queued
    }

    private suspend fun writeDelete(
        driveId: Uuid,
        uniqueId: Uuid,
        enqueue: (suspend (original: HomebaseFile) -> EnqueueResult)?,
    ): MutationOutcome {
        val credentials = credentialsManager.requireActiveCredentials()

        val existingFile = dbm.driveMainIndex.selectHomebaseFileByUnique(
            credentials.getIdentityId(), driveId, uniqueId
        ) ?: return MutationOutcome.NoRow

        if (enqueue != null) {
            gate("delete", uniqueId) { enqueue(existingFile) }?.let { return it }
        }

        // A view-once tombstone's age (updated - created) decides Opened vs Expired, so it carries
        // the real delete time, as the server's own tombstone does.
        val deletedAt = if (existingFile.fileMetadata.appData.dataType == ChatProtocol.ChatViewOnceMessageDataType) {
            maxOf(existingFile.optimisticStamp(), UnixTimeUtc())
        } else {
            existingFile.optimisticStamp()
        }
        val deletedFile = existingFile.copy(
            fileState = FileState.Deleted,
            fileMetadata = existingFile.fileMetadata.copy(
                updated = deletedAt,
                payloads = emptyList(),
                appData = existingFile.fileMetadata.appData.copy(
                    content = if (existingFile.fileMetadata.appData.dataType == ChatProtocol.ChatViewOnceMessageDataType) {
                        TombstoneRetention.viewOnceKindOnly(existingFile.fileMetadata.appData.content)
                    } else "",
                    previewThumbnail = null,
                    // Belt-and-suspenders: HomebaseFile.isSoftDeleted() checks BOTH
                    // markers and the defragmenter's SoftDeleteArchivalMismatch
                    // classifier asserts the two stay in sync. Unread-count SQL now
                    // filters on fileState directly, so this mirror is no longer
                    // required for that purpose — but removing it would make every
                    // fresh soft-delete look like drift the defragmenter would try
                    // to repair.
                    archivalStatus = ArchivalStatus.Removed,
                )
            )
        )

        try {
            upsertAndEmit(credentials.getIdentityId(), driveId, deletedFile)
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) {
                "Optimistic delete failed (non-fatal, already queued) for uniqueId=$uniqueId"
            }
        }

        return MutationOutcome.Queued
    }

    private suspend fun writeReactionToggle(
        driveId: Uuid,
        uniqueId: Uuid,
        reactionJson: String,
        enqueue: suspend (original: HomebaseFile) -> EnqueueResult,
    ): Pair<ToggleReactionResultType, MutationOutcome> = reactionLockFor(driveId, uniqueId).withLock {
        val credentials = credentialsManager.requireActiveCredentials()

        val existingFile = dbm.driveMainIndex.selectHomebaseFileByUnique(
            credentials.getIdentityId(), driveId, uniqueId
        ) ?: return@withLock Pair(ToggleReactionResultType.None, MutationOutcome.NoRow)

        gate("reaction toggle", uniqueId) { enqueue(existingFile) }?.let {
            return@withLock Pair(ToggleReactionResultType.None, it)
        }

        val lastModified = existingFile.optimisticStamp()

        // isAdding is per-user, not per-aggregate: in groups, another user
        // having reacted with the same emoji must not flip our toggle into a
        // remove. localReactions is the per-user mirror; ChatMessageStream
        // decodes it into MessageUiModel.ownReactions on every BatchReceived,
        // so updating it here also closes the rapid-tap race against the cap.
        val currentLocalReactions =
            existingFile.fileMetadata.localAppData?.localReactions.orEmpty()
        val isAdding = reactionJson !in currentLocalReactions
        val updatedLocalReactions = if (isAdding) {
            currentLocalReactions + reactionJson
        } else {
            currentLocalReactions.filterNot { it == reactionJson }
        }

        val currentReactions =
            existingFile.fileMetadata.reactionPreview?.reactions.orEmpty().toMutableMap()
        // The map key is server-assigned and may differ from reactionJson, so find by value.
        val existingKey = currentReactions.entries
            .firstOrNull { it.value.reactionContent == reactionJson }
            ?.key
        val existing = existingKey?.let { currentReactions[it] }

        val updatedReactions = if (isAdding) {
            if (existing == null) {
                currentReactions[reactionJson] = ReactionEntry(
                    key = reactionJson,
                    count = 1,
                    reactionContent = reactionJson
                )
            } else {
                currentReactions[existingKey] = existing.copy(count = existing.count + 1)
            }
            currentReactions
        } else {
            if (existing != null) {
                val newCount = existing.count - 1
                if (newCount <= 0) currentReactions.remove(existingKey)
                else currentReactions[existingKey] = existing.copy(count = newCount)
            }
            currentReactions
        }

        val updatedFile = existingFile.copy(
            fileMetadata = existingFile.fileMetadata.copy(
                updated = lastModified,
                reactionPreview = (existingFile.fileMetadata.reactionPreview
                    ?: ReactionSummary()).copy(
                    reactions = updatedReactions
                ),
                localAppData = (existingFile.fileMetadata.localAppData
                    ?: LocalAppMetadata()).copy(
                    localReactions = updatedLocalReactions
                ),
            )
        )

        try {
            upsertAndEmit(credentials.getIdentityId(), driveId, updatedFile)
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) {
                "Optimistic reaction toggle failed (non-fatal, already queued) for uniqueId=$uniqueId"
            }
        }

        val resultType = if (isAdding)
            ToggleReactionResultType.Added
        else
            ToggleReactionResultType.Deleted
        Pair(resultType, MutationOutcome.Queued)
    }

    // Null means "queued, go ahead". A throw from the enqueue (recipient resolution,
    // typically) is a refusal like any other; only cancellation propagates.
    private suspend fun gate(
        what: String,
        uniqueId: Uuid,
        enqueue: suspend () -> EnqueueResult,
    ): MutationOutcome.Refused? {
        val result = try {
            enqueue()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Logger.e(throwable = t, tag = TAG) {
                "Optimistic $what: enqueue threw for uniqueId=$uniqueId — row left untouched"
            }
            return MutationOutcome.Refused(t)
        }
        if (result.enqueued) return null
        Logger.w(tag = TAG) {
            "Optimistic $what: outbox enqueue → $result for uniqueId=$uniqueId — row left untouched"
        }
        return MutationOutcome.Refused((result as? EnqueueResult.Failed)?.cause)
    }

    // Emits only what passed the DriveMainIndex monotonic guard: a host write that landed
    // between the read and this upsert owns the row, and observers must not see the stale
    // optimistic copy.
    private suspend fun upsertAndEmit(identityId: Uuid, driveId: Uuid, file: HomebaseFile) {
        val written = fileProcessor.baseUpsertEntryZapZap(
            identityId = identityId,
            driveId = driveId,
            fileHeaders = listOf(file),
            cursor = null
        )
        if (written.isEmpty()) {
            Logger.w(tag = TAG) {
                "Optimistic write for fileId=${file.fileId} lost to a newer row — not emitted"
            }
            return
        }
        eventBus.emit(
            BackendEvent.DataEvent.BatchReceived(
                driveId = driveId,
                batchData = written,
            )
        )
    }

    // Stamped past the row that was read so the mutation wins the DriveMainIndex
    // monotonic guard.
    private fun HomebaseFile.optimisticStamp(): UnixTimeUtc =
        fileMetadata.updated.addMilliseconds(1)

    suspend fun stampConversationExitedAt(driveId: Uuid, conversationId: Uuid, dependencyUniqueId: Uuid? = null): LocalAppDataWrite? =
        stampConversationLocalAppData(driveId, conversationId, "stampConversationExitedAt", dependencyUniqueId) {
            it.copy(lastExitedAt = UnixTimeUtc())
        }

    suspend fun stampConversationArchivedAt(
        driveId: Uuid,
        conversationId: Uuid,
        archivedAt: UnixTimeUtc?,
        dependencyUniqueId: Uuid? = null,
    ): LocalAppDataWrite? =
        stampConversationLocalAppData(driveId, conversationId, "stampConversationArchivedAt", dependencyUniqueId) {
            it.copy(archivedAt = archivedAt)
        }

    suspend fun stampConversationLastReadTime(
        driveId: Uuid,
        conversationId: Uuid,
        newLastReadTime: UnixTimeUtc,
        latestMessageTimestamp: UnixTimeUtc? = null,
        lastReadArrivedAt: UnixTimeUtc? = null,
        lastMessagePreview: suspend (inFile: LastMessagePreview?) -> LastMessagePreview? = { it },
    ): LocalAppDataWrite? =
        stampConversationLocalAppData(driveId, conversationId, "stampConversationLastReadTime") {
            it.copy(
                // Never back: a write for the preview alone carries the read time this device knows.
                lastReadTime = UnixTimeUtc.later(it.lastReadTime, newLastReadTime),
                // Ride the list sort key along with the lastRead push — no separate
                // write. Monotonic so a device behind on sync can't stamp an older
                // last-message time over a newer one another device already pushed.
                latestMessageTimestamp = UnixTimeUtc.later(it.latestMessageTimestamp, latestMessageTimestamp),
                lastReadArrivedAt = UnixTimeUtc.later(it.lastReadArrivedAt, lastReadArrivedAt),
                lastMessagePreview = lastMessagePreview(it.lastMessagePreview),
            )
        }

    /**
     * Stamp the conversation's unsent composer [draft] (markdown, or null to
     * clear) into its owner-private `localAppData.content`, tagged with
     * [updatedAt] for last-write-wins across the owner's devices. Preserves the
     * sibling fields (lastRead / exitedAt / sort key) via the shared
     * read-modify-write, and applies the LWW guard in [withDraftLww]. #1122.
     */
    suspend fun stampConversationDraft(
        driveId: Uuid,
        conversationId: Uuid,
        draft: String?,
        updatedAt: UnixTimeUtc,
    ): LocalAppDataWrite? =
        stampConversationLocalAppData(driveId, conversationId, "stampConversationDraft") {
            it.withDraftLww(draft, updatedAt)
        }

    /** Drops the draft and the preview, unless the conversation was started again since the caller read its file. */
    suspend fun clearDeletedConversationTexts(driveId: Uuid, conversationId: Uuid): LocalAppDataWrite? =
        stampConversationLocalAppData(driveId, conversationId, "clearDeletedConversationTexts", onlyIf = { it.isDeletedWithTexts() }) {
            it.copy(draft = null, draftUpdatedAt = UnixTimeUtc.later(it.draftUpdatedAt, UnixTimeUtc()), lastMessagePreview = null)
        }

    /** Goes out behind the write that makes the file active again. */
    suspend fun clearConversationDeletedAt(driveId: Uuid, conversationId: Uuid): LocalAppDataWrite? =
        stampConversationLocalAppData(
            driveId, conversationId, "clearConversationDeletedAt", dependencyUniqueId = conversationId,
            onlyIf = { it.conversationLocalAppData()?.deletedAt != null },
        ) {
            it.copy(deletedAt = null)
        }

    suspend fun stampConversationMomentsSeenUpTo(
        driveId: Uuid,
        conversationId: Uuid,
        seenUpTo: UnixTimeUtc,
    ): LocalAppDataWrite? =
        stampConversationLocalAppData(driveId, conversationId, "stampConversationMomentsSeenUpTo") {
            it.copy(momentsSeenUpTo = UnixTimeUtc.later(it.momentsSeenUpTo, seenUpTo))
        }

    /**
     * Generic sibling of [stampConversationLastReadTime] for non-chat callers
     * (e.g. the moments feed "last viewed" watermark, which has no
     * [ConversationLocalAppDataJson] of its own): optimistically writes the
     * already-serialized [content] into [uniqueId]'s `localAppData.content`,
     * emits a `BatchReceived` so live readers converge, and returns the outbox
     * request that pushes it to the server. Returns null when the target file
     * isn't present locally (same contract as the chat path — the caller
     * leaves its state pending and retries). The caller enqueues the returned
     * request via `OutboxSync`.
     */
    suspend fun stampLocalAppDataContent(
        driveId: Uuid,
        uniqueId: Uuid,
        content: String,
        opName: String = "stampLocalAppDataContent",
    ): UpdateLocalAppdataContentOutboxRequest? {
        val credentials = credentialsManager.requireActiveCredentials()
        val existingFile = dbm.driveMainIndex.selectHomebaseFileByUnique(
            credentials.getIdentityId(), driveId, uniqueId
        ) ?: run {
            Logger.d(tag = TAG) {
                "OptimisticWriter.$opName: uniqueId=$uniqueId NOT FOUND in DriveMainIndex — skipping"
            }
            return null
        }
        return pushLocalAppDataContent(existingFile, driveId, content, opName)
    }

    @OptIn(ExperimentalEncodingApi::class)
    private suspend fun stampConversationLocalAppData(
        driveId: Uuid,
        conversationId: Uuid,
        opName: String,
        dependencyUniqueId: Uuid? = null,
        onlyIf: (HomebaseFile) -> Boolean = { true },
        mutate: suspend (ConversationLocalAppDataJson) -> ConversationLocalAppDataJson,
    ): LocalAppDataWrite? = localAppDataLocks.lockFor(driveId, conversationId).withLock {
        stampConversationLocalAppDataLocked(driveId, conversationId, opName, onlyIf, mutate)
            ?.let { LocalAppDataWrite(it, outboxSync.enqueueLatest(it, dependencyUniqueId = dependencyUniqueId)) }
    }

    private suspend fun stampConversationLocalAppDataLocked(
        driveId: Uuid,
        conversationId: Uuid,
        opName: String,
        onlyIf: (HomebaseFile) -> Boolean,
        mutate: suspend (ConversationLocalAppDataJson) -> ConversationLocalAppDataJson,
    ): UpdateLocalAppdataContentOutboxRequest? {
        Logger.d(tag = "MarkAsRead") {
            "OptimisticWriter.$opName: enter convo=$conversationId drive=$driveId"
        }
        val credentials = credentialsManager.requireActiveCredentials()

        val existingFile = dbm.driveMainIndex.selectHomebaseFileByUnique(
            credentials.getIdentityId(), driveId, conversationId
        ) ?: run {
            Logger.w(tag = "MarkAsRead") {
                "OptimisticWriter.$opName: convo=$conversationId NOT FOUND in DriveMainIndex — skipping"
            }
            return null
        }

        if (!onlyIf(existingFile)) return null
        // The write moves the file's time, which a deleted one's deletion is known by.
        val localAppData = (existingFile.conversationLocalAppData() ?: ConversationLocalAppDataJson())
            .copy(deletedAt = if (existingFile.isSoftDeleted()) existingFile.deletedSince() else null)
        val updatedLocalAppData = mutate(localAppData)
        val content = OdinSystemSerializer.serialize(updatedLocalAppData).let {
            // The preview gives way to a long draft: too much would keep the read time from being saved too.
            if (updatedLocalAppData.lastMessagePreview == null || it.encodeToByteArray().size <= MAX_LOCAL_APP_DATA_BYTES) it
            else OdinSystemSerializer.serialize(updatedLocalAppData.copy(lastMessagePreview = null))
        }

        return pushLocalAppDataContent(existingFile, driveId, content, opName)
    }

    /**
     * Shared tail of the localAppData-content write path: stamp [content] onto
     * [existingFile]'s `localAppData`, optimistically upsert + emit, and return
     * the (pre-encrypted) outbox request. Extracted verbatim from
     * [stampConversationLocalAppData] so chat and non-chat callers share one
     * encryption/upsert contract.
     */
    @OptIn(ExperimentalEncodingApi::class)
    private suspend fun pushLocalAppDataContent(
        existingFile: HomebaseFile,
        driveId: Uuid,
        content: String,
        opName: String,
    ): UpdateLocalAppdataContentOutboxRequest? {
        val credentials = credentialsManager.requireActiveCredentials()

        val lastModified = existingFile.optimisticStamp()
        val updatedFile = existingFile.copy(
            fileMetadata = existingFile.fileMetadata.copy(
                localAppData = (existingFile.fileMetadata.localAppData ?: LocalAppMetadata()).copy(
                    content = content
                ),
                updated = lastModified
            )
        )

        val localOnly = existingFile.isLocalOnlyPlaceholder

        // Pre-encrypt while we still have access to the key header. The outbox
        // processes this later, possibly after the participant-update has removed
        // us from the group — at which point getFileHeader returns isEncrypted=false
        // and the server rejects the update with "A string IV is required".
        val ivBase64: Base64Bytes?
        val encryptedContent: String?
        if (localOnly) {
            ivBase64 = null
            encryptedContent = content
        } else if (existingFile.serverFileIsEncrypted) {
            val iv = ByteArrayUtil.getRndByteArray(16)
            val keyHeader = KeyHeader(iv = iv, aesKey = existingFile.keyHeader.aesKey)
            val encrypted = keyHeader.encryptDataAes(content.encodeToByteArray())
            ivBase64 = Base64Bytes(iv)
            encryptedContent = Base64.encode(encrypted)
        } else {
            ivBase64 = null
            encryptedContent = content
        }

        return try {
            val batch = listOf(updatedFile)
            fileProcessor.baseUpsertEntryZapZap(
                identityId = credentials.getIdentityId(),
                driveId = driveId,
                fileHeaders = batch,
                cursor = null
            )
            eventBus.emit(
                BackendEvent.DataEvent.BatchReceived(
                    driveId = driveId,
                    batchData = batch,
                )
            )
            Logger.d(tag = "MarkAsRead") {
                "OptimisticWriter.$opName: optimistic local upsert ok fileId=${existingFile.fileId} encrypted=${existingFile.serverFileIsEncrypted} → returning UpdateLocalAppdataContentOutboxRequest"
            }
            if (localOnly) {
                logLocalOnlySkipOnce(existingFile)
                null
            } else {
                UpdateLocalAppdataContentOutboxRequest(
                    driveId = driveId,
                    fileId = existingFile.fileId,
                    versionTag = null,
                    content = encryptedContent,
                    iv = ivBase64
                )
            }
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "$opName failed for fileId=${existingFile.fileId}" }
            Logger.e(throwable = e, tag = "MarkAsRead") { "OptimisticWriter.$opName FAILED fileId=${existingFile.fileId}" }
            null
        }
    }

    private suspend fun logLocalOnlySkipOnce(file: HomebaseFile) {
        val uniqueId = file.fileMetadata.appData.uniqueId ?: return
        if (localOnlySkipLock.withLock { loggedLocalOnlySkips.add(uniqueId) }) {
            Logger.w(tag = TAG) {
                "conversation uniqueId=$uniqueId is local-only (no server file); read-state stays on this device"
            }
        }
    }

    suspend fun isLocalOnlyConversation(driveId: Uuid, conversationId: Uuid): Boolean {
        val file = dbm.driveMainIndex.selectHomebaseFileByUnique(
            credentialsManager.requireActiveCredentials().getIdentityId(), driveId, conversationId
        )
        return file?.isLocalOnlyPlaceholder == true
    }

    /**
     * Blindly writes all given tags to the file's localAppData, replacing any existing tags.
     * Callers are responsible for merging with or removing from the existing tag list as needed.
     */
    suspend fun updateLocalTags(
        driveId: Uuid,
        uniqueId: Uuid,
        newTags: List<Uuid>
    ) {
        val credentials = credentialsManager.requireActiveCredentials()

        try {
            val written = fileProcessor.mutateByUniqueId(credentials.getIdentityId(), driveId, uniqueId) { existing ->
                existing.copy(
                    fileMetadata = existing.fileMetadata.copy(
                        localAppData = (existing.fileMetadata.localAppData ?: LocalAppMetadata()).copy(
                            tags = newTags.distinct()
                        ),
                        updated = existing.optimisticStamp()
                    )
                )
            } ?: return

            eventBus.emit(
                BackendEvent.DataEvent.BatchReceived(
                    driveId = driveId,
                    batchData = listOf(written),
                )
            )
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Optimistic tag update failed for uniqueId=$uniqueId" }
        }
    }
}

/** How an optimistic mutation ended. [Queued] means the server request is durable; the local
 *  write is best-effort after that. [Refused] carries the enqueue failure, if any. */
sealed interface MutationOutcome {
    data object Queued : MutationOutcome
    data object NoRow : MutationOutcome
    data class Refused(val cause: Throwable?) : MutationOutcome
}

/** A conversation's localAppData stamped locally, and how queuing its push went. */
data class LocalAppDataWrite(val request: UpdateLocalAppdataContentOutboxRequest, val queued: EnqueueResult)

/**
 * One stamp-and-queue of a conversation's localAppData at a time, app-wide (OptimisticWriter is a factory): the
 * draft, read marker, exit and moments seen-up-to share that content, so interleaved writes would drop each other's
 * field or queue snapshots out of order.
 */
class LocalAppDataLocks {
    private val locks = mutableMapOf<Pair<Uuid, Uuid>, Mutex>()
    private val guard = Mutex()

    suspend fun lockFor(driveId: Uuid, conversationId: Uuid): Mutex =
        guard.withLock { locks.getOrPut(driveId to conversationId) { Mutex() } }
}
