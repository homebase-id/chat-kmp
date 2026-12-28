package id.homebase.api.client.drives.files

import co.touchlab.kermit.Logger
import id.homebase.api.client.ClientException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.ServerException
import id.homebase.api.client.isExistingFileWithUniqueId
import id.homebase.api.client.KeyHeader
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.upload.CreateFileResult
import id.homebase.api.client.drives.upload.DriveUploadProvider
import id.homebase.api.client.drives.upload.PayloadUploadReceipt
import id.homebase.api.client.drives.upload.TagUntouchedFileOutboxRequest
import id.homebase.api.client.drives.upload.FileUpdateInstructionSet
import id.homebase.api.client.drives.upload.LocalAppData
import id.homebase.api.client.drives.upload.UpdateFileByUniqueIdRequest
import id.homebase.api.client.drives.upload.UpdateFileOverPeerRequest
import id.homebase.api.client.drives.upload.UpdateLocalAppdataContentOutboxRequest
import id.homebase.api.client.drives.upload.UpdateLocalMetadataTagsOutboxRequest
import id.homebase.api.client.drives.upload.UpdateLocale
import id.homebase.api.client.drives.upload.UpdateManifest
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.drives.upload.validateForUpload
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.client.drives.files.reactions.DriveFileGroupReactionProvider
import id.homebase.api.client.drives.files.reactions.PeerReactionTarget
import id.homebase.api.client.drives.files.reactions.ReactionContent
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.client.drives.files.reactions.SetReactionsOutboxRequest
import id.homebase.api.client.drives.files.reactions.ToggleReactionOutboxRequest
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.peer.PeerDriveUploadProvider
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.serialization.OutboxSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxUploader
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import id.homebase.api.youauth.AppClients
import id.homebase.api.client.isUnauthorized
import kotlin.coroutines.cancellation.CancellationException
import id.homebase.api.youauth.AppNotSignedIn
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.DriveKeys
import id.homebase.api.youauth.ZkKeyStore
import kotlin.uuid.Uuid

internal fun UploadFileRequest.countsAsSent(failure: ClientException): Boolean =
    existingFileIsSuccess && failure.isExistingFileWithUniqueId()

class DriveOutboxUploader(
    driveUploadProvider: DriveUploadProvider,
    private val fileProvider: DriveFileProvider,
    operationsProvider: DriveFileOperationsProvider,
    reactionProvider: DriveFileGroupReactionProvider,
    private val databaseManager: DatabaseManager,
    private val credentialsManager: CredentialsManager,
    peerUploadProvider: PeerDriveUploadProvider,
    fileHttpProvider: DriveFileHttpProvider,
    private val apps: AppClients = AppClients(),
    private val seals: RecipientSeals,
) : OutboxUploader {

    private class Sender(
        val uploads: DriveUploadProvider,
        val files: DriveFileProvider,
        val keys: DriveKeys,
        val reactions: DriveFileGroupReactionProvider,
        val fileHttp: DriveFileHttpProvider,
        val operations: DriveFileOperationsProvider,
        val peerUploads: PeerDriveUploadProvider,
        private val app: AppSession? = null,
    ) {
        // A mini-app's send that failed for want of its sign-in, refused or gone meanwhile, waits for the next one.
        // Signing the app out is its own sign-in's call, never the outbox's.
        suspend fun <T> send(block: suspend Sender.() -> T): T = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (app != null && (e.isUnauthorized() || !app.signedIn)) throw AppNotSignedIn(app.app.slug, e)
            throw e
        }
    }

    private val own = Sender(driveUploadProvider, fileProvider, ZkKeyStore, reactionProvider, fileHttpProvider, operationsProvider, peerUploadProvider)

    // A row goes with the app it names, else its drive's own app, else this app; an app signed out holds it.
    private suspend fun senderOf(clientId: String? = null, drive: Uuid? = null): Sender {
        val app = clientId?.let(apps::of) ?: drive?.let(apps.drives::appOf) ?: return own
        if (!app.session.ready()) throw AppNotSignedIn(app.session.app.slug)
        return Sender(app.uploads, app.files, app.driveKeys, app.reactions, app.fileHttp, app.operations, app.peerUploads, app.session)
    }

    override suspend fun upload(
        outboxRecord: Outbox,
        eventBus: EventBus
    ) {
        try {
            when (outboxRecord.uploadType) {
                UploadNewFile -> uploadNewFile(outboxRecord, eventBus)
                UploadNewFileOverPeer -> uploadNewFileOverPeer(outboxRecord, eventBus)
                UpdateFile -> updateFile(outboxRecord, eventBus)
                DeleteFile -> deleteFile(outboxRecord)
                UpdateLocalMetadataTags -> updateLocalMetadataTags(outboxRecord)
                UpdateLocalMetadataContent -> updateLocalMetadataContent(outboxRecord)
                SendReadReceiptByFileIds -> sendReadReceiptByFileIds(outboxRecord)
                ToggleReaction -> toggleReaction(outboxRecord)
                SetReactions -> setReactions(outboxRecord)
                DeleteFilesByGroupId -> deleteFilesByGroupId(outboxRecord)
                TransformKeyHeaders -> transformKeyHeaders(outboxRecord)
                TagUntouchedFile -> tagUntouchedFile(outboxRecord)
                UpdateFileOverPeer -> updateFileOverPeer(outboxRecord)
                DeleteFileOverPeer -> deleteFileOverPeer(outboxRecord)
            }
        } catch (e: ClientException) {
            // Always rethrow — never swallow a terminal error by returning
            // normally. Doing so used to make OutboxSync take the success path
            // and emit ItemCompleted for an upload the server rejected (the
            // bubble showed *sent* for a message that never landed). All
            // permanent-vs-retryable classification lives in
            // [classifyPermanentFailure]; OutboxSync drops permanent failures
            // with an honest OutboxItemDropped.
            Logger.e(
                "$TAG upload: failing outbox item ${outboxRecord.uniqueId} " +
                        "uploadType=${outboxRecord.uploadType} status=${e.status} " +
                        "errorCode=${e.errorCode} message=${e.message}"
            )
            throw e
        }
    }

    // The file is the drive owner's, so our placeholder takes only the shared gtid, the one name a reaction can use.
    private suspend fun uploadNewFileOverPeer(outboxRecord: Outbox, eventBus: EventBus) {
        val request = OutboxSerializer.decode<UploadFileRequest>(outboxRecord)
        request.validateForUpload()
        val gate = WholePercentProgressGate()
        // Its drive is the other identity's, whose alias may be one of ours an app owns: only the app it names sends it.
        val result = senderOf(request.app).send {
            peerUploads.uploadFileOverPeer(request, onProgress = { sent, total ->
                gate.admit(percentOf(sent, total))?.let { pct ->
                    eventBus.emit(BackendEvent.OutboxEvent.ItemProgress(outboxRecord.driveId, outboxRecord.uniqueId, pct, sent))
                }
            })
        }
        Logger.i(
            "$TAG uploadNewFileOverPeer: success uniqueId=${request.metadata.appData.uniqueId} " +
                "remoteGtid=${result?.remoteGlobalTransitIdFileIdentifier?.globalTransitId} " +
                "recipientStatus=${result?.recipientStatus?.entries?.joinToString { "${it.key}=${it.value}" }}"
        )
        val remoteGtid = result?.remoteGlobalTransitIdFileIdentifier?.globalTransitId ?: return
        // Best-effort, MUST never throw: the file is sent, and a throw here would re-send it.
        runCatching { adoptGlobalTransitId(request, remoteGtid, eventBus) }.onFailure {
            Logger.w("$TAG uploadNewFileOverPeer: gtid adopt failed (non-fatal) uniqueId=${request.metadata.appData.uniqueId}", it)
        }
    }

    private suspend fun adoptGlobalTransitId(request: UploadFileRequest, globalTransitId: Uuid, eventBus: EventBus) =
        adoptIntoLocalRow(request, eventBus) { local ->
            if (local.fileMetadata.globalTransitId != null) return@adoptIntoLocalRow null
            local.copy(fileMetadata = local.fileMetadata.copy(globalTransitId = globalTransitId))
        }

    // [adopt] returns null when the row already holds what it would set; `updated` is bumped so the upsert wins.
    private suspend fun adoptIntoLocalRow(
        request: UploadFileRequest,
        eventBus: EventBus,
        adopt: (HomebaseFile) -> HomebaseFile?,
    ) {
        val uniqueId = request.metadata.appData.uniqueId ?: return
        val identityId = credentialsManager.requireActiveCredentials().getIdentityId()
        val local = databaseManager.driveMainIndex
            .selectHomebaseFileByUnique(identityId, request.driveId, uniqueId) ?: return
        val adopted = adopt(local) ?: return
        val bumped = adopted.copy(
            fileMetadata = adopted.fileMetadata.copy(updated = local.fileMetadata.updated.addMilliseconds(1)),
        )
        val written = MainIndexMetaHelpers.HomebaseFileProcessor(databaseManager)
            .baseUpsertEntryZapZap(identityId, request.driveId, listOf(bumped), cursor = null)
        if (written.isNotEmpty()) eventBus.emit(BackendEvent.DataEvent.BatchReceived(request.driveId, written))
    }

    private suspend fun uploadNewFile(outboxRecord: Outbox, eventBus: EventBus) {
        val unsealed = OutboxSerializer.decode<UploadFileRequest>(outboxRecord)
        // Pre-flight: catch oversize thumbs / payload-key typos / etc.
        // before the network call so the row drops on attempt 1 via the
        // existing isPermanentFailure path instead of after a wasted
        // round-trip. See UploadValidation.kt.
        unsealed.validateForUpload()
        val request = unsealed.sealedForRecipients(seals)
        Logger.d("$TAG uploadNewFile: uniqueId=${request.metadata.appData.uniqueId} fileType=${request.metadata.appData.fileType} driveId=${request.driveId}")
        try {
            // Throttle to whole-percent steps via WholePercentProgressGate: the HTTP client
            // fires onProgress per chunk, so an un-gated multi-MB upload emitted hundreds of
            // suspending ItemProgress events at the same integer percent, flooding the
            // EventBus buffer (extraBufferCapacity=10) and parking the producer against ~32
            // subscribers. The gate caps it at ≤101 emits (0..100) per upload and is local to
            // this call, so concurrent uploads never race on it.
            val gate = WholePercentProgressGate()
            val result = senderOf(request.app, request.driveId).send { uploads.uploadFile(request, onProgress = { sent, total ->
                gate.admit(percentOf(sent, total))?.let { pct ->
                    eventBus.emit(BackendEvent.OutboxEvent.ItemProgress(outboxRecord.driveId, outboxRecord.uniqueId, pct, sent))
                }
            }) }
            val rStatus = result?.recipientStatus
            if (rStatus.isNullOrEmpty()) {
                Logger.d(
                    "$TAG uploadNewFile: success uniqueId=${request.metadata.appData.uniqueId} " +
                            "fileId=${result?.fileId} (no recipients)"
                )
            } else {
                Logger.i(
                    "$TAG uploadNewFile: success uniqueId=${request.metadata.appData.uniqueId} " +
                            "fileId=${result.fileId} " +
                            "recipientStatus=${rStatus.entries.joinToString { "${it.key}=${it.value}" }}"
                )
            }
            // Best-effort, MUST never throw: an exception after a successful
            // upload would read as upload failure to OutboxSync and re-send
            // the file.
            if (result != null) {
                runCatching { rekeyCacheAfterCreate(request, result) }.onFailure {
                    Logger.w("$TAG uploadNewFile: cache rekey failed (non-fatal) uniqueId=${request.metadata.appData.uniqueId}", it)
                }
                if (request.fileSystemType == FileSystemType.Comment) {
                    runCatching { adoptServerIdentity(request, result, eventBus) }.onFailure {
                        Logger.w("$TAG uploadNewFile: server identity adopt failed (non-fatal) uniqueId=${request.metadata.appData.uniqueId}", it)
                    }
                }
            }
        // region Recovery: missing conversation file
        // If the server already has a file with this uniqueId (e.g. stale/archived
        // from a previous install), convert the failed UploadNewFile into an
        // UpdateFileByUniqueId so the client's fresh content lands on the server.
        } catch (e: ClientException) {
            if (request.countsAsSent(e)) {
                Logger.i("$TAG uploadNewFile: uniqueId=${request.metadata.appData.uniqueId} already on the server, counts as sent")
                return
            }
            if (e.isExistingFileWithUniqueId()) {
                Logger.w(
                    "$TAG uploadNewFile: uniqueId=${request.metadata.appData.uniqueId} " +
                            "got ExistingFileWithUniqueId (server already has this file) — " +
                            "converting to update so client content is not lost. " +
                            "fileType=${request.metadata.appData.fileType} error=${e.message}"
                )
                retryAsUpdate(request, outboxRecord, eventBus)
                return
            }
            Logger.e("$TAG uploadNewFile: failed uniqueId=${request.metadata.appData.uniqueId} status=${e.status} errorCode=${e.errorCode} message=${e.message}")
            throw e
        }
        // endregion
    }

    /**
     * Move the file's seeded payload-cache entries from the optimistic
     * (client-minted) fileId to the server-assigned one, now that the upload
     * response tells us both the new fileId and — via [CreateFileResult.payloads]
     * receipts — each payload's server `lastModified` (the version segment of
     * the thumbnail cache key). Doing this here, rather than at sync-back,
     * works for every drive (chat, Vault, Moments), needs no UI state, and
     * lands before the synced file re-renders under the new fileId.
     *
     * The old fileId comes from the local optimistic record, which still holds
     * it at this moment (sync-back hasn't replaced the row yet). No local
     * record, or one already carrying the server fileId → nothing to move.
     * On servers that pre-date the receipts field, thumbs are skipped (their
     * target keys need the server lastModified) and only payload entries move;
     * the orphaned thumb seeds age out via LRU.
     */
    private suspend fun rekeyCacheAfterCreate(request: UploadFileRequest, result: CreateFileResult) {
        val uniqueId = request.metadata.appData.uniqueId ?: return
        val identityId = credentialsManager.requireActiveCredentials().getIdentityId()
        val local = databaseManager.driveMainIndex
            .selectHomebaseFileByUnique(identityId, request.driveId, uniqueId) ?: return
        if (local.fileId == result.fileId) return

        val descriptors = stampDescriptorsWithReceipts(local.fileMetadata.payloads.orEmpty(), result.payloads)
        if (descriptors.isEmpty()) return

        fileProvider.rekeyCachedFile(request.driveId, local.fileId, result.fileId, descriptors)
        Logger.d(
            "$TAG rekeyCacheAfterCreate: moved cache entries uniqueId=$uniqueId " +
                    "old=${local.fileId} new=${result.fileId} receipts=${result.payloads.size}"
        )
    }

    // Sync never reads the Comment file system, so this is the only way the local copy learns the fileId and
    // versionTag its edit and delete are addressed by. Runs after the rekey, which keys off the optimistic fileId.
    private suspend fun adoptServerIdentity(request: UploadFileRequest, result: CreateFileResult, eventBus: EventBus) =
        adoptIntoLocalRow(request, eventBus) { local ->
            if (local.fileMetadata.versionTag != null) return@adoptIntoLocalRow null
            local.copy(
                fileId = result.fileId,
                fileMetadata = local.fileMetadata.copy(
                    versionTag = result.newVersionTag,
                    globalTransitId = result.globalTransitId ?: local.fileMetadata.globalTransitId,
                ),
            )
        }

    // region Recovery: missing conversation file — retry UploadNewFile as update
    /**
     * When an UploadNewFile fails with ExistingFileWithUniqueId, the server already
     * has a file with this uniqueId (e.g. a stale/archived version). Convert the
     * original upload request into an UpdateFileByUniqueId so the client's fresh
     * content (participants, keys) lands on the server instead of being discarded.
     */
    private suspend fun retryAsUpdate(
        original: UploadFileRequest,
        outboxRecord: Outbox,
        eventBus: EventBus
    ) {
        val uniqueId = original.metadata.appData.uniqueId
            ?: error("Cannot retry as update — no uniqueId in metadata")

        Logger.d("$TAG retryAsUpdate: fetching server file header for uniqueId=$uniqueId driveId=${original.driveId}")
        val sender = senderOf(original.app, original.driveId)
        val serverFile = sender.send { files.getFileHeaderByUid(original.driveId, uniqueId) }
        val versionTag = serverFile?.fileMetadata?.versionTag

        if (serverFile == null) {
            Logger.e("$TAG retryAsUpdate: server returned 404 for uniqueId=$uniqueId — file does not exist on server despite ExistingFileWithUniqueId error. Aborting retry.")
            error("retryAsUpdate: server file not found for uniqueId=$uniqueId")
        }

        Logger.d(
            "$TAG retryAsUpdate: server file found for uniqueId=$uniqueId " +
                    "versionTag=$versionTag " +
                    "fileType=${serverFile.fileMetadata.appData.fileType} " +
                    "fileState=${serverFile.fileState} " +
                    "recipients=${original.transitOptions?.recipients?.size ?: 0}"
        )

        // Lost-ack recovery: the original UploadNewFile already landed on the
        // server (that's *why* it reports ExistingFileWithUniqueId) — only the
        // success response was lost to a dropped connection. For a
        // payload-carrying request we can neither skip nor replay the update:
        // re-sending the pre-encrypted bytes reuses the original payload IV, and
        // the server rejects an unchanged IV with MustRotateKeyHeaderIvWhenUpdating
        // ("When updating a file, you must change the Iv") on every retry —
        // a deterministic ~48h loop (see the homebase.log image-to-Leela stall).
        // The bytes on disk are sealed under that IV so we can't safely re-key
        // them in memory. But we don't need to: the server already holds our
        // file and payloads under our own key. Mark the row complete (Sent).
        if (serverFileIsOurLandedCreate(original, serverFile)) {
            Logger.i(
                "$TAG retryAsUpdate: server already holds our create for uniqueId=$uniqueId " +
                        "(AES key matches, payload(s) present) — treating as Sent (lost-ack create), " +
                        "skipping the payload-IV-reuse update that the server would reject"
            )
            return
        }

        if (serverFileIsOurLandedHeaderOnlyCreate(original, serverFile)) {
            Logger.i(
                "$TAG retryAsUpdate: server already holds our create for uniqueId=$uniqueId " +
                        "(same key header and content, header-only) — treating as Sent (lost-ack create)"
            )
            return
        }

        // The server rejects an update whose AES key differs from the existing
        // file's ("AES key must match"). When the client's key has diverged
        // (local DB lost the key and minted a fresh one, or a replaceEnqueue
        // superseded an in-flight create carrying a different key), re-encrypt
        // a header-only request with the SERVER's key — the owner can always
        // read it off the fetched header. Payload-carrying requests can't be
        // re-keyed (bytes are pre-encrypted on disk); they fall through to the
        // standard path and, on divergence, the server rejection drops the row
        // (see OutboxFailureClassifier).
        val rekeyed = rekeyedUpdateForExistingServerFile(
            original = original,
            serverKeyHeader = serverFile.keyHeader,
            serverVersionTag = versionTag,
        )
        if (rekeyed != null) {
            Logger.w(
                "$TAG retryAsUpdate: re-encrypted the header under a fresh IV with the server's key for uniqueId=$uniqueId " +
                        "(local key diverged=${original.keyHeader.aesKey != serverFile.keyHeader.aesKey})"
            )
        }

        // The server can't compare AES keys on a drive it can't open, so it would take this update under another key.
        if (rekeyed == null && original.metadata.isEncrypted && sender.send { keys.isZeroKnowledgeDrive(original.driveId) } &&
            original.keyHeader.aesKey != serverFile.keyHeader.aesKey
        ) {
            throw ZkKeyMismatchException(uniqueId)
        }

        // Standard path: original.metadata is already encrypted (encryptContent
        // was called before the request was serialized into the outbox). Just
        // stamp the versionTag.
        val updateRequest = (rekeyed ?: UpdateFileByUniqueIdRequest(
            driveId = original.driveId,
            uniqueId = uniqueId,
            keyHeader = original.keyHeader,
            instructions = sameKeyUpdateInstructions(original),
            metadata = original.metadata.copy(versionTag = versionTag),
            payloads = original.payloads,
            thumbnails = original.thumbnails,
            sealDescriptorContent = original.sealDescriptorContent,
        )).sealedForRecipients(seals)

        Logger.d("$TAG retryAsUpdate: sending update for uniqueId=$uniqueId versionTag=$versionTag")
        // Whole-percent throttle — see uploadNewFile above.
        val gate = WholePercentProgressGate()
        val updateResult = sender.send { uploads.updateFileByUniqueId(updateRequest, onProgress = { sent, total ->
            gate.admit(percentOf(sent, total))?.let { pct ->
                // isCreate stays true: update-shaped on the wire, but this row is a
                // create and still carries `original.payloads` — real media bytes.
                eventBus.emit(BackendEvent.OutboxEvent.ItemProgress(outboxRecord.driveId, outboxRecord.uniqueId, pct, sent, isCreate = true))
            }
        }) }
        val rStatus = updateResult?.recipientStatus
        if (rStatus.isNullOrEmpty()) {
            Logger.i(
                "$TAG retryAsUpdate: SUCCESS — uniqueId=$uniqueId updated on server " +
                        "(was ExistingFileWithUniqueId) fileId=${updateResult?.fileId} (no recipients)"
            )
        } else {
            Logger.i(
                "$TAG retryAsUpdate: SUCCESS — uniqueId=$uniqueId updated on server " +
                        "(was ExistingFileWithUniqueId) fileId=${updateResult.fileId} " +
                        "recipientStatus=${rStatus.entries.joinToString { "${it.key}=${it.value}" }}"
            )
        }
    }
    // endregion

    private suspend fun updateFile(outboxRecord: Outbox, eventBus: EventBus) {
        val unsealed = OutboxSerializer.decode<UpdateFileByUniqueIdRequest>(outboxRecord)
        // Pre-flight: same gate as uploadNewFile — see UploadValidation.kt.
        unsealed.validateForUpload()
        val request = unsealed.sealedForRecipients(seals)
        // Whole-percent throttle — see uploadNewFile above.
        val gate = WholePercentProgressGate()
        val result = senderOf(request.app, request.driveId).send { uploads.updateFileByUniqueId(request, onProgress = { sent, total ->
            gate.admit(percentOf(sent, total))?.let { pct ->
                eventBus.emit(BackendEvent.OutboxEvent.ItemProgress(outboxRecord.driveId, outboxRecord.uniqueId, pct, sent, isCreate = false))
            }
        }) }
        val rStatus = result?.recipientStatus
        if (rStatus.isNullOrEmpty()) {
            Logger.d(
                "$TAG updateFile: success uniqueId=${request.uniqueId} " +
                        "fileId=${result?.fileId} (no recipients)"
            )
        } else {
            Logger.i(
                "$TAG updateFile: success uniqueId=${request.uniqueId} " +
                        "fileId=${result.fileId} " +
                        "recipientStatus=${rStatus.entries.joinToString { "${it.key}=${it.value}" }}"
            )
        }
    }

    // Over-peer rows go on the app they name: their drive is the other identity's.
    private suspend fun updateFileOverPeer(outboxRecord: Outbox) {
        val request = OutboxSerializer.decode<UpdateFileOverPeerRequest>(outboxRecord)
        senderOf(request.app).send { uploads.updateFileOverPeer(request) }
        Logger.i("$TAG updateFileOverPeer: queued uniqueId=${request.uniqueId} on ${request.owner}")
    }

    private suspend fun deleteFileOverPeer(outboxRecord: Outbox) {
        val request = OutboxSerializer.decode<DeleteFileOverPeerRequest>(outboxRecord)
        senderOf(request.app).send { files.deleteFileOverPeer(request) }
        Logger.i("$TAG deleteFileOverPeer: queued uniqueId=${request.uniqueId} on ${request.owner}")
    }

    private suspend fun deleteFile(outboxRecord: Outbox) {
        val request = OutboxSerializer.decode<DeleteLocalFilesByFileIdRequest>(outboxRecord)
        senderOf(drive = request.driveId).send {
            val fileIds = request.fileIds + request.uniqueIds.mapNotNull { uniqueId ->
                val header = try {
                    files.getFileHeaderByUid(request.driveId, uniqueId, identityNotFoundOnly = true)
                } catch (e: NotFoundException) {
                    // A proxy's 404 says nothing about the file; as NotFound it would drop the row on its first attempt.
                    throw FileNotThereYetException(uniqueId)
                }
                // A create stopped after its last byte may still be committing: look again before deciding it never landed.
                if (header == null) {
                    if (outboxRecord.checkOutCount < STOPPED_CREATE_LOOKUPS - 1) throw FileNotThereYetException(uniqueId)
                    Logger.i("$TAG deleteFile: stopped create never landed uniqueId=$uniqueId")
                }
                header?.fileId
            }
            if (fileIds.isEmpty()) return@send
            if (request.hardDelete) {
                fileIds.forEach { fileId -> files.hardDeleteFile(request.driveId, fileId, request.recipients) }
            } else {
                files.deleteFiles(request.driveId, fileIds, request.recipients, request.fileSystemType)
            }
        }
    }

    private suspend fun updateLocalMetadataTags(outboxRecord: Outbox) {
        val request = OutboxSerializer.decode<UpdateLocalMetadataTagsOutboxRequest>(outboxRecord)
        val driveId = request.file.targetDrive.alias
        Logger.d(tag = "MarkAsRead") {
            "DriveOutboxUploader.updateLocalMetadataTags: outboxRow=${outboxRecord.uniqueId} drive=$driveId fileId=${request.file.fileId} uniqueId=${request.uniqueId} hasRequestVersionTag=${request.versionTag != null}"
        }
        // Resolve the CURRENT server file at send time, not the fileId captured at
        // enqueue. For an own-send that enqueue-time fileId is a temp id the create
        // rekeys to the server id (rekeyCacheAfterCreate). Resolving by the stable
        // uniqueId via getFileHeaderByUid returns the real server fileId + its current
        // localAppData.versionTag even before the local DriveMainIndex row has rekeyed
        // (that only happens on sync-back), so a just-confirmed message pins on the
        // first attempt. Both branches hit the server — same cost as the pre-existing
        // fileId lookup — so the drop-guard stays server-authoritative: a genuinely
        // missing file 404s → drop (mirrors updateLocalMetadataContent). A null
        // versionTag is fine — the FIRST localAppData write is treated as a create; the
        // old "null versionTag ⇒ NotFound" guard wrongly conflated a missing versionTag
        // with a missing file.
        senderOf(drive = driveId).send {
            val header = if (request.uniqueId != null) {
                files.getFileHeaderByUid(driveId, request.uniqueId)
            } else {
                files.getFileHeader(driveId, Uuid.parse(request.file.fileId))
            }
            if (header == null) {
                Logger.w(tag = "MarkAsRead") {
                    "DriveOutboxUploader.updateLocalMetadataTags: dropping outboxRow=${outboxRecord.uniqueId} drive=$driveId fileId=${request.file.fileId} uniqueId=${request.uniqueId} — file no longer present on server"
                }
                throw NotFoundException()
            }
            // Never request.versionTag: a localAppData content write on the same file
            // (e.g. leave's exitedAt stamp) can bump it before this row sends.
            val versionTag = header.fileMetadata.localAppData?.versionTag?.toString()
            uploads.uploadLocalMetadataTags(
                file = request.file.copy(fileId = header.fileId.toString()),
                localAppData = LocalAppData(versionTag = versionTag, tags = request.tags)
            )
        }
    }

    private suspend fun updateLocalMetadataContent(outboxRecord: Outbox) {
        val request = OutboxSerializer.decode<UpdateLocalAppdataContentOutboxRequest>(outboxRecord)
        Logger.d(tag = "MarkAsRead") {
            "DriveOutboxUploader.updateLocalMetadataContent: outboxRow=${outboxRecord.uniqueId} drive=${request.driveId} fileId=${request.fileId} hasIv=${request.iv != null}"
        }
        val sender = senderOf(drive = request.driveId)
        val file = sender.send { files.getFileHeader(request.driveId, request.fileId) }
            ?: run {
                Logger.w(tag = "MarkAsRead") {
                    "DriveOutboxUploader.updateLocalMetadataContent: dropping outboxRow=${outboxRecord.uniqueId} drive=${request.driveId} fileId=${request.fileId} — local file no longer present"
                }
                throw NotFoundException()
            }
        val versionTag = request.versionTag
            ?: file.fileMetadata.localAppData?.versionTag?.toString()
        try {
            sender.send {
                uploads.uploadLocalMetadataContent(
                    driveId = request.driveId,
                    file = file,
                    localAppData = LocalAppData(versionTag = versionTag, content = request.content, iv = request.iv)
                )
            }
            Logger.d(tag = "MarkAsRead") {
                "DriveOutboxUploader.updateLocalMetadataContent: server accepted — outboxRow=${outboxRecord.uniqueId} fileId=${request.fileId} versionTag=$versionTag"
            }
        } catch (t: Throwable) {
            Logger.e(throwable = t, tag = "MarkAsRead") {
                "DriveOutboxUploader.updateLocalMetadataContent: FAILED outboxRow=${outboxRecord.uniqueId} drive=${request.driveId} fileId=${request.fileId}"
            }
            throw t
        }
    }

    private suspend fun sendReadReceiptByFileIds(outboxRecord: Outbox) {
        val request = OutboxSerializer.decode<SendReadReceiptByFileIdsOutboxRequest>(outboxRecord)
        Logger.d(tag = "MarkAsRead") {
            "DriveOutboxUploader.sendReadReceiptByFileIds: outboxRow=${outboxRecord.uniqueId} drive=${request.driveId} fileIdsCount=${request.fileIds.size}"
        }
        try {
            senderOf(drive = request.driveId).send {
                operations.sendReadReceiptBatch(driveId = request.driveId, fileIds = request.fileIds)
            }
            Logger.d(tag = "MarkAsRead") {
                "DriveOutboxUploader.sendReadReceiptByFileIds: server accepted — outboxRow=${outboxRecord.uniqueId}"
            }
        } catch (t: Throwable) {
            Logger.e(throwable = t, tag = "MarkAsRead") {
                "DriveOutboxUploader.sendReadReceiptByFileIds: FAILED outboxRow=${outboxRecord.uniqueId} drive=${request.driveId}"
            }
            throw t
        }
    }

    private suspend fun transformKeyHeaders(outboxRecord: Outbox) {
        val request = OutboxSerializer.decode<TransformKeyHeadersOutboxRequest>(outboxRecord)
        val sender = senderOf(drive = request.driveId)
        val result = try {
            sender.send { operations.transformKeyHeaders(request.driveId, request.files) }
        } catch (e: Exception) {
            throw keyHeaderTransformFailure(e)
        }
        val refused = result.results.filter { it.errorCode != null }
        Logger.i(tag = TAG) { "transformKeyHeaders: drive=${request.driveId} stored=${result.results.size - refused.size}/${request.files.size}" }
        if (refused.isNotEmpty()) {
            Logger.w(tag = TAG) { "transformKeyHeaders: kept sealed ${refused.joinToString { "${it.fileId}:${it.errorCode}" }}" }
        }
    }

    // The file can still be on its way by a route of its own (an iOS background upload), so not there yet is retried.
    private suspend fun tagUntouchedFile(outboxRecord: Outbox) {
        val request = OutboxSerializer.decode<TagUntouchedFileOutboxRequest>(outboxRecord)
        val answer = senderOf(drive = request.driveId).send {
            val file = files.getFileHeaderByUid(request.driveId, request.uniqueId) ?: throw FileNotThereYetException(request.uniqueId)
            fileHttp.updateLocalTags(request.driveId, listOf(file.fileId), add = request.tags, remove = emptyList(), localVersionTag = Uuid.NIL.takeIf { request.onlyIfUntouched })
        }.results.single()
        when (answer.errorCode) {
            null, OdinClientErrorCode.FileNotFound -> Unit
            OdinClientErrorCode.VersionTagMismatch -> Logger.i(tag = TAG) { "tagUntouchedFile: ${request.uniqueId}'s local data was written already, left as it is" }
            else -> throw IllegalStateException("tagUntouchedFile: ${request.uniqueId} refused: ${answer.errorCode}")
        }
    }

    private suspend fun toggleReaction(outboxRecord: Outbox) {
        val request = OutboxSerializer.decode<ToggleReactionOutboxRequest>(outboxRecord)
        senderOf(drive = request.driveId).send {
            reactions.toggleReaction(
                driveId = request.driveId,
                fileId = request.fileId,
                reaction = request.reaction,
                recipients = request.recipients,
            )
        }
    }

    // Rows for the same file may be checked out by parallel workers; a newer
    // set-state must apply strictly after an older in-flight one, or the two
    // interleave and the older one's adds land last.
    private val reactionSetLocks = mutableMapOf<Uuid, Mutex>()
    private val reactionSetLocksGuard = Mutex()

    private suspend fun setReactions(outboxRecord: Outbox) {
        val request = OutboxSerializer.decode<SetReactionsOutboxRequest>(outboxRecord)
        val lock = reactionSetLocksGuard.withLock {
            reactionSetLocks.getOrPut(request.peer?.globalTransitId ?: request.fileId) { Mutex() }
        }
        val row = outboxRecord.uniqueId
        Logger.i(
            "$TAG setReactions: row=$row file=${request.fileId} attempt=${outboxRecord.checkOutCount + 1} " +
                "remove=${request.remove} add=${request.add} recipients=${request.recipients.size}"
        )
        lock.withLock {
            // A feed-drive copy: the app asks no React there, and the reaction belongs on the original.
            request.peer?.let { return@withLock setPeerReactions(row, it, request) }
            val sender = senderOf(request.app, request.driveId)
            for (reaction in request.remove) {
                try {
                    sender.send {
                        reactions.deleteReaction(
                            driveId = request.driveId,
                            fileId = request.fileId,
                            reaction = reaction,
                            recipients = request.recipients,
                            fileSystemType = request.fileSystemType,
                        )
                    }
                    Logger.i("$TAG setReactions: row=$row deleted $reaction")
                } catch (t: Throwable) {
                    Logger.e("$TAG setReactions: row=$row FAILED deleting $reaction: ${t.message}")
                    throw t
                }
            }
            for (reaction in request.add) {
                try {
                    sender.send {
                        reactions.addReaction(
                            driveId = request.driveId,
                            fileId = request.fileId,
                            reaction = reaction,
                            recipients = request.recipients,
                            fileSystemType = request.fileSystemType,
                        )
                    }
                    Logger.i("$TAG setReactions: row=$row added $reaction")
                } catch (e: ClientException) {
                    // The server's add is not idempotent: a reaction that already landed (an
                    // earlier attempt of this row, or the user's other device) is a 400. The
                    // desired state holds, so it is a success for a set-state row.
                    if (!e.isDuplicateReaction()) {
                        Logger.e("$TAG setReactions: row=$row FAILED adding $reaction: ${e.message}")
                        throw e
                    }
                    Logger.i("$TAG setReactions: row=$row $reaction already present — treating as applied")
                } catch (t: Throwable) {
                    Logger.e("$TAG setReactions: row=$row FAILED adding $reaction: ${t.message}")
                    throw t
                }
            }
        }
    }

    // The peer answers a duplicate add with the same 400 as a missing file, so converge on what it already holds.
    private suspend fun setPeerReactions(row: Uuid, peer: PeerReactionTarget, request: SetReactionsOutboxRequest) {
        try {
            val self = credentialsManager.requireActiveCredentials().domain
            senderOf(request.app).send {
                // By emoji, not raw JSON: another client may have written the same reaction in another JSON shape.
                val held = reactions.listPeerReactionsByIdentity(peer, self).groupBy(::reactionEmoji)
                request.remove.flatMap { held[reactionEmoji(it)].orEmpty() }
                    .forEach { reactions.deletePeerReaction(peer, it) }
                request.add.filter { reactionEmoji(it) !in held }.forEach { reactions.addPeerReaction(peer, it) }
            }
            Logger.i("$TAG setReactions: row=$row applied on ${peer.odinId}")
        } catch (t: Throwable) {
            Logger.e("$TAG setReactions: row=$row FAILED on ${peer.odinId}: ${t.message}")
            throw t
        }
    }

    private fun reactionEmoji(raw: String): String =
        runCatching { OdinSystemSerializer.deserialize<ReactionContent>(raw).emoji }.getOrDefault(raw)

    private fun ClientException.isDuplicateReaction(): Boolean =
        status == 400 && message?.contains("duplicate reaction", ignoreCase = true) == true

    private suspend fun deleteFilesByGroupId(outboxRecord: Outbox) {
        val request = OutboxSerializer.decode<DeleteFilesByGroupIdOutboxRequest>(outboxRecord)
        senderOf(drive = request.driveId).send { files.deleteFilesByGroupId(request.driveId, request.groupIds) }
    }

    private fun percentOf(sent: Long, total: Long?) =
        if (total != null && total > 0) (sent.toFloat() / total.toFloat()) * 100f else 0f

    companion object {
        private const val TAG = "DriveOutboxUploader"
        // On the outbox's backoff: now, 30 s and 90 s later.
        private const val STOPPED_CREATE_LOOKUPS = 3
        const val UploadNewFile = 1L
        const val UpdateFile = 2L
        const val DeleteFile = 3L
        const val UpdateLocalMetadataTags = 4L
        const val UpdateLocalMetadataContent = 5L
        const val SendReadReceiptByFileIds = 7L
        const val ToggleReaction = 8L
        const val DeleteFilesByGroupId = 9L
        // 10 and 11 belong to ScheduledPushOutboxUploader; CompositeOutboxUploader routes on these ids.
        const val SetReactions = 12L
        const val TransformKeyHeaders = 13L
        const val UploadNewFileOverPeer = 14L
        const val TagUntouchedFile = 15L
        const val UpdateFileOverPeer = 16L
        const val DeleteFileOverPeer = 17L
    }
}

// The server refusing the whole request is final; no answer (offline, a gateway's 502-504, 408, 429) waits like any outbox item.
internal fun keyHeaderTransformFailure(e: Exception): Exception = when {
    e is ClientException || e is ForbiddenException -> KeyHeaderTransformRefused(e)
    e is ServerException && e.status in 500..599 && e.status !in 502..504 -> KeyHeaderTransformRefused(e)
    else -> e
}

class FileNotThereYetException(uniqueId: Uuid) : Exception("no file with uniqueId $uniqueId yet")

/** A key header transform the server refused: never retried, another device converts the files later. */
class KeyHeaderTransformRefused(cause: Throwable) : Exception("key header transform refused: ${cause.message}", cause)

/**
 * Root-cause fix for the "AES key must match" drop (see
 * OutboxFailureClassifier): when `retryAsUpdate` converts a failed
 * UploadNewFile into an update and the client's AES key has diverged from the
 * server file's, re-encrypt the request with the SERVER's key (fresh IV) so
 * the update is acceptable instead of deterministically rejected. The IV is
 * always fresh, also when the keys match: the server refuses an update that
 * reuses the file's IV.
 *
 * Returns null when re-keying doesn't apply and the standard versionTag-stamp
 * path is correct or the only option:
 *  - the request isn't encrypted, or the server header has no usable key;
 *  - the request carries payloads or thumbnails: their bytes are
 *    pre-encrypted on disk with the client key, and re-encrypting
 *    arbitrarily large media in memory is not safe. Those requests take the
 *    standard path; on divergence the server rejects and the row drops with
 *    the classifier's reason — the owning flows self-heal (location
 *    re-flushes its buffer, chat offers Retry).
 *
 * Pure given its inputs (plus IV randomness) — unit-tested in
 * RetryAsUpdateRekeyTest.
 */
@OptIn(ExperimentalEncodingApi::class)
/**
 * How a create that met its own file on the server is sent as an update under the same key and IV: its recipients'
 * sealed key headers still fit, being under that IV.
 */
internal fun sameKeyUpdateInstructions(original: UploadFileRequest) = FileUpdateInstructionSet(
    transferIv = ByteArrayUtil.getRndByteArray(16),
    locale = UpdateLocale.Local,
    recipients = original.transitOptions?.recipients ?: emptyList(),
    manifest = UpdateManifest.build(
        payloads = original.payloads,
        toDeletePayloads = null,
        thumbnails = original.thumbnails,
        generatePayloadIv = false
    ),
    recipientKeyHeaders = original.transitOptions?.recipientKeyHeaders,
)

internal suspend fun rekeyedUpdateForExistingServerFile(
    original: UploadFileRequest,
    serverKeyHeader: KeyHeader,
    serverVersionTag: Uuid?,
): UpdateFileByUniqueIdRequest? {
    if (!original.metadata.isEncrypted) return null
    if (serverKeyHeader == KeyHeader.empty()) return null
    if (original.payloads.isNotEmpty() || original.thumbnails.isNotEmpty()) return null
    val uniqueId = original.metadata.appData.uniqueId ?: return null

    val newKeyHeader = KeyHeader(
        iv = ByteArrayUtil.getRndByteArray(16),
        aesKey = serverKeyHeader.aesKey,
    )

    // encryptContent stored Base64(AES(plaintext, clientKey)) — recover the
    // plaintext with the client key, re-encrypt with the server key.
    val reEncryptedContent = original.metadata.appData.content?.let { contentB64 ->
        val plaintext = original.keyHeader.decrypt(Base64.decode(contentB64))
        Base64.encode(newKeyHeader.encryptDataAes(plaintext))
    }

    return UpdateFileByUniqueIdRequest(
        driveId = original.driveId,
        uniqueId = uniqueId,
        keyHeader = newKeyHeader,
        instructions = FileUpdateInstructionSet(
            transferIv = ByteArrayUtil.getRndByteArray(16),
            locale = UpdateLocale.Local,
            recipients = original.transitOptions?.recipients ?: emptyList(),
            manifest = UpdateManifest.build(
                payloads = emptyList(),
                toDeletePayloads = null,
                thumbnails = emptyList(),
                generatePayloadIv = false,
            ),
        ),
        metadata = original.metadata.copy(
            versionTag = serverVersionTag,
            appData = original.metadata.appData.copy(content = reEncryptedContent),
        ),
        payloads = emptyList(),
        thumbnails = emptyList(),
    )
}

/**
 * Prepare a local file's payload descriptors for a cache re-key by stamping
 * each with its upload receipt's server-assigned `uid`/`lastModified` (the
 * thumbnail cache key's version segment). A descriptor with no matching
 * receipt — an old server that doesn't return receipts — keeps its payload
 * entry movable but has its thumbnail list stripped: without the server
 * lastModified its thumb target keys can't be computed, so those seeds are
 * left to age out via LRU rather than copied to dead keys.
 */
internal fun stampDescriptorsWithReceipts(
    localPayloads: List<PayloadDescriptor>,
    receipts: List<PayloadUploadReceipt>,
): List<PayloadDescriptor> {
    val receiptsByKey = receipts.associateBy { it.key.lowercase() }
    return localPayloads.map { descriptor ->
        val receipt = receiptsByKey[descriptor.key.lowercase()]
        if (receipt != null) {
            descriptor.copy(uid = receipt.uid, lastModified = receipt.lastModified)
        } else {
            descriptor.copy(thumbnails = null)
        }
    }
}

/**
 * True when the server file already carrying our uniqueId is OUR OWN
 * already-landed create whose success ack was lost (e.g. the connection
 * dropped right after the server created the file — the
 * `SocketException: Software caused connection abort` case). The signal:
 *
 *  - the request is payload-carrying (header-only requests are
 *    [serverFileIsOurLandedHeaderOnlyCreate]'s);
 *  - the server file's AES key equals ours — a random 256-bit key only matches
 *    if the server file is the one *we* created, not a stale/foreign file that
 *    happens to share the (also random) uniqueId;
 *  - every payload we were uploading is already present in the server header,
 *    so nothing is missing and there is genuinely nothing left to send.
 *
 * When this holds, [DriveOutboxUploader.retryAsUpdate] returns without issuing
 * the update PATCH — the row completes and the message shows Sent — instead of
 * replaying the original payload IV, which the server rejects forever.
 *
 * Pure given its inputs — unit-tested in RetryAsUpdateRecoverLostAckTest.
 */
internal fun serverFileIsOurLandedCreate(
    original: UploadFileRequest,
    serverFile: HomebaseFile,
): Boolean {
    if (original.payloads.isEmpty()) return false
    val serverKey = serverFile.keyHeader
    if (serverKey == KeyHeader.empty()) return false
    if (original.keyHeader.aesKey != serverKey.aesKey) return false
    val serverPayloadKeys = serverFile.fileMetadata.payloads?.mapTo(mutableSetOf()) { it.key } ?: emptySet()
    return original.payloads.all { it.key in serverPayloadKeys }
}

/**
 * The header-only twin of [serverFileIsOurLandedCreate]: the server holds exactly our create
 * (same key header, so same AES key and IV, and the same content), so only its reply was lost.
 * An update would reuse the IV and be rejected with "you must change the Iv".
 */
@OptIn(ExperimentalEncodingApi::class)
internal suspend fun serverFileIsOurLandedHeaderOnlyCreate(
    original: UploadFileRequest,
    serverFile: HomebaseFile,
): Boolean {
    if (original.payloads.isNotEmpty() || original.thumbnails.isNotEmpty()) return false
    if (!original.metadata.isEncrypted) return false
    val serverKey = serverFile.keyHeader
    if (serverKey == KeyHeader.empty() || serverKey != original.keyHeader) return false
    val ourContent = original.metadata.appData.content?.let { original.keyHeader.decrypt(Base64.decode(it)).decodeToString() }
    return ourContent == serverFile.fileMetadata.appData.content
}

/** A payload-carrying retry whose AES key differs from the file it would update on a zero-knowledge drive. */
class ZkKeyMismatchException(uniqueId: Uuid) :
    IllegalStateException("The AES key must match the existing file's: uniqueId=$uniqueId is on a zero-knowledge drive")

// Sealed at each attempt, under the key header it sends: an update's IV is new. A send sealed to one drive already
// (sealedTo) or carrying its seals (a create retried under the same IV) is left as it is.
internal suspend fun UploadFileRequest.sealedForRecipients(seals: RecipientSeals): UploadFileRequest {
    val options = transitOptions ?: return this
    if (!metadata.isEncrypted || sealedTo != null || options.recipientKeyHeaders != null) return this
    val recipients = options.recipients.orEmpty().distinct()
    val sealed = seals.seal(options.remoteTargetDrive?.alias ?: driveId, recipients, keyHeader) ?: return this
    return copy(transitOptions = options.copy(recipients = recipients, recipientKeyHeaders = sealed))
}

internal suspend fun UpdateFileByUniqueIdRequest.sealedForRecipients(seals: RecipientSeals): UpdateFileByUniqueIdRequest {
    val key = keyHeader ?: return this
    if (!metadata.isEncrypted || instructions.recipientKeyHeaders != null) return this
    val recipients = instructions.recipients.distinct()
    val sealed = seals.seal(driveId, recipients, key) ?: return this
    return copy(instructions = instructions.copy(recipients = recipients, recipientKeyHeaders = sealed))
}
