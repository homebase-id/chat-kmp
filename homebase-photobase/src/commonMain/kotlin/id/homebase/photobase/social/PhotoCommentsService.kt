package id.homebase.photobase.social

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileStateFilter
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.GlobalTransitIdFileIdentifier
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.drives.files.DeleteLocalFilesByFileIdRequest
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.upload.SendContents
import id.homebase.api.client.drives.upload.TransitOptions
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.common.toSecureByteArray
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.EnqueueResult
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.QueryBatch
import id.homebase.api.util.truncateToCodePoints
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.photobase.parseRecord
import id.homebase.upload.MediaUpdateSpec
import id.homebase.upload.MediaUploadSpec
import id.homebase.upload.UploadOutcome
import id.homebase.upload.UploadService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

@Serializable
data class PhotoCommentContent(val version: Int, val body: String)

data class PhotoComment(
    val id: Uuid,
    val photoId: Uuid,
    /** Null on our own comments. */
    val senderOdinId: OdinId?,
    val body: String,
    val userDateMs: Long,
    /** Null until the server has the comment; it can't be edited before then. */
    val versionTag: Uuid?,
    /** Its id on the server, where its reactions are; null until read from there. */
    val fileId: Uuid? = null,
    val reactions: ReactionSummary? = null,
)

/** Who a photo's comments and reactions go to, ourselves left out. */
fun interface PhotoAudience {
    suspend fun of(photoId: Uuid): List<OdinId>

    companion object {
        // Every photo is owner-only until albums can be shared.
        val OwnerOnly = PhotoAudience { emptyList() }
    }
}

/**
 * Comments on photos, as the feed has them: each is a Comment file on the Photos drive whose referencedFile is the
 * photo. The server holds them; the device keeps only its own, as written, until the server has them.
 */
class PhotoCommentsService(
    private val databaseManager: DatabaseManager,
    private val credentialsManager: CredentialsManager,
    private val eventBus: EventBus,
    private val uploadService: UploadService,
    private val optimisticWriter: OptimisticWriter,
    private val outboxSync: OutboxSync,
    private val driveQueryProvider: DriveQueryProvider,
    private val scope: CoroutineScope,
    private val audience: PhotoAudience = PhotoAudience.OwnerOnly,
) {
    private val drive = PhotobaseProtocol.DriveAlias
    private val targetDrive = TargetDrive(PhotobaseProtocol.DriveAlias, PhotobaseProtocol.DriveType)
    private val changed = MutableSharedFlow<Uuid>(extraBufferCapacity = 16)
    // The server's copies as last read, for an edit or delete of one this device never had.
    private val serverCopies = mutableMapOf<Uuid, Pair<Uuid, HomebaseFile>>()
    // Deleted here, and dropped from what the server returns until its delete lands.
    private val deleted = mutableSetOf<Uuid>()

    /** The photo's comments, oldest first, read again on our own changes and on a sync of them. */
    fun commentsOf(photoId: Uuid): Flow<List<PhotoComment>> = merge(
        eventBus.rereadOn(drive, { it.isCommentOn(photoId) }) { },
        changed.filter { it == photoId }.map { },
    ).map { read(photoId) }

    /** Reads the photo's comments again, after their reactions changed. */
    fun refresh(photoId: Uuid) {
        changed.tryEmit(photoId)
    }

    private suspend fun read(photoId: Uuid): List<PhotoComment> {
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return emptyList()
        val local = QueryBatch(identityId).queryBatchAsync(
            dbm = databaseManager,
            driveId = drive,
            noOfItems = MAX_COMMENTS,
            sortOrder = QueryBatchSortOrder.NewestFirst,
            sortField = QueryBatchSortField.UserDate,
            fileSystemType = 0,
            filetypesAnyOf = listOf(PhotobaseProtocol.CommentFileType),
            groupIdAnyOf = listOf(photoId),
            fileState = FileStateFilter.All,
        ).records
        val (gone, kept) = local.partition { it.isSoftDeleted() }
        val server = photo(identityId, photoId)?.let { serverComments(it) }.orEmpty()
        val self = credentialsManager.getActiveCredentials()?.domain
        val dropped = synchronized(deleted) { deleted.toSet() } + gone.mapNotNull { it.fileMetadata.appData.uniqueId }
        synchronized(serverCopies) { server.forEach { file -> file.fileMetadata.appData.uniqueId?.let { serverCopies[it] = photoId to file } } }
        val serverFiles = server.associateBy { it.fileMetadata.appData.uniqueId }
        val comments = server.mapNotNull { it.toPhotoComment(photoId, self, onServer = true) }.associateBy { it.id }.toMutableMap()
        // Ours as written here stand until the server's copy is as new.
        for (row in kept) {
            val mine = row.toPhotoComment(photoId, self) ?: continue
            val there = serverFiles[mine.id]
            if (there != null && there.fileMetadata.updated.milliseconds >= row.fileMetadata.updated.milliseconds) continue
            val theirs = comments[mine.id]
            comments[mine.id] = mine.copy(fileId = theirs?.fileId, reactions = theirs?.reactions, versionTag = theirs?.versionTag ?: mine.versionTag)
        }
        return comments.values.filterNot { it.id in dropped }.sortedBy { it.userDateMs }.takeLast(MAX_COMMENTS)
    }

    private suspend fun serverComments(photo: HomebaseFile): List<HomebaseFile> {
        val photoGlobalTransitId = photo.fileMetadata.globalTransitId ?: return emptyList()
        return try {
            driveQueryProvider.queryBatch(
                driveId = drive,
                request = QueryBatchRequest(
                    queryParams = FileQueryParams(fileType = listOf(PhotobaseProtocol.CommentFileType), groupId = listOf(photoGlobalTransitId)),
                    resultOptionsRequest = QueryBatchResultOptionsRequest(
                        maxRecords = MAX_COMMENTS,
                        includeMetadataHeader = true,
                        ordering = QueryBatchSortOrder.NewestFirst,
                        sorting = QueryBatchSortField.UserDate,
                    ),
                ),
                fileSystemType = FileSystemType.Comment,
                // Each is locked with the photo's key.
                externalFileKey = { _, _, _, _ -> photo.keyHeader.aesKey },
            ).searchResults
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Offline the device's own still show.
            Logger.w(throwable = e, tag = TAG) { "comments on $photoGlobalTransitId not read: ${e.message}" }
            emptyList()
        }
    }

    suspend fun post(photoId: Uuid, body: String, commentId: Uuid = Uuid.random()) {
        val identityId = credentialsManager.requireActiveCredentials().getIdentityId()
        val photo = photo(identityId, photoId) ?: error("photo $photoId isn't here")
        val photoGlobalTransitId = photo.fileMetadata.globalTransitId ?: error("photo $photoId isn't on the server yet")
        val recipients = audience.of(photoId)
        val metadata = metadata(
            commentId, photoId, body, UnixTimeUtc.now().milliseconds, recipients, versionTag = null,
            GlobalTransitIdFileIdentifier(photoGlobalTransitId, targetDrive),
        )
        val outcome = uploadService.upload(
            MediaUploadSpec(
                driveId = drive,
                uniqueId = commentId,
                // The Photos drive is SelectiveShare: a comment there is locked with the photo's key.
                keyHeader = KeyHeader(ByteArrayUtil.getRndByteArray(16), photo.keyHeader.aesKey.toByteArray().toSecureByteArray()),
                bundle = null,
                // The Comment writer refuses a groupId; the device's copy keeps it, to be found by its photo.
                metadata = metadata.withoutGroup(),
                optimisticMetadata = metadata,
                transit = recipients.takeIf { it.isNotEmpty() }?.let { TransitOptions(recipients = it, sendContents = SendContents.All) },
                originalRecipientCount = recipients.size,
                requestFileSystemType = FileSystemType.Comment,
                withCommentedFileKey = true,
                seedCache = false,
            ),
            scope = scope,
        )
        check(outcome is UploadOutcome.Enqueued) { "comment not queued: $outcome" }
        changed.tryEmit(photoId)
    }

    suspend fun edit(commentId: Uuid, versionTag: Uuid, body: String) {
        val local = local(commentId)
        val (photoId, existing) = local?.let { row -> (row.fileMetadata.appData.groupId ?: error("comment $commentId has no photo")) to row }
            ?: synchronized(serverCopies) { serverCopies[commentId] }
            ?: throw IllegalArgumentException("comment not found: $commentId")
        val serverTag = synchronized(serverCopies) { serverCopies[commentId] }?.second?.fileMetadata?.versionTag
        check(versionTag == existing.fileMetadata.versionTag || versionTag == serverTag) { "VersionTag mismatch" }
        val recipients = audience.of(photoId)
        val userDate = existing.fileMetadata.appData.userDate ?: existing.fileMetadata.created.milliseconds
        val metadata = metadata(commentId, photoId, body, userDate, recipients, versionTag, existing.fileMetadata.referencedFile)
        val outcome = uploadService.updateFile(
            MediaUpdateSpec(
                driveId = drive,
                uniqueId = commentId,
                keyHeader = KeyHeader(iv = ByteArrayUtil.getRndByteArray(16), aesKey = existing.keyHeader.aesKey),
                metadata = metadata.withoutGroup(),
                optimisticMetadata = metadata,
                requestFileSystemType = FileSystemType.Comment,
                withCommentedFileKey = true,
                recipients = recipients,
                replace = true,
                writeOptimistic = local != null,
            ),
            scope = scope,
        )
        check(outcome is UploadOutcome.Enqueued) { "comment edit not queued: $outcome" }
        changed.tryEmit(photoId)
    }

    suspend fun delete(commentId: Uuid) {
        val local = local(commentId)
        val server = synchronized(serverCopies) { serverCopies[commentId] }
        val photoId = local?.fileMetadata?.appData?.groupId ?: server?.first ?: return
        val recipients = audience.of(photoId).takeIf { it.isNotEmpty() }
        if (local != null) {
            optimisticWriter.deleteFile(drive, commentId, recipients, fileSystemType = FileSystemType.Comment)
        } else if (server != null) {
            val request = DeleteLocalFilesByFileIdRequest(drive, listOf(server.second.fileId), recipients, fileSystemType = FileSystemType.Comment)
            check(outboxSync.tryEnqueue(request) is EnqueueResult.Enqueued) { "comment delete not queued: $commentId" }
        }
        synchronized(deleted) { deleted += commentId }
        changed.tryEmit(photoId)
    }

    private suspend fun photo(identityId: Uuid, photoId: Uuid): HomebaseFile? =
        databaseManager.driveMainIndex.selectHomebaseFileByUnique(identityId, drive, photoId)

    private suspend fun local(commentId: Uuid): HomebaseFile? {
        val identityId = credentialsManager.requireActiveCredentials().getIdentityId()
        return databaseManager.driveMainIndex.selectHomebaseFileByUnique(identityId, drive, commentId)
    }

    private fun metadata(
        commentId: Uuid, photoId: Uuid, body: String, userDate: Long, recipients: List<OdinId>, versionTag: Uuid?,
        photo: GlobalTransitIdFileIdentifier?,
    ) = UploadFileMetadata(
        allowDistribution = recipients.isNotEmpty(),
        isEncrypted = true,
        versionTag = versionTag,
        appData = UploadAppFileMetaData(
            uniqueId = commentId,
            groupId = photoId,
            fileType = PhotobaseProtocol.CommentFileType,
            userDate = userDate,
            content = commentContent(body),
        ),
        referencedFile = photo,
    )

    private fun UploadFileMetadata.withoutGroup() = copy(appData = appData.copy(groupId = null))

    private companion object {
        const val MAX_COMMENTS = 1000
        const val TAG = "PhotoCommentsService"
    }
}

/** [read] at once, then again on every synced batch on [drive] holding a file that [matches]. */
internal fun <T> EventBus.rereadOn(drive: Uuid, matches: (HomebaseFile) -> Boolean, read: suspend () -> T): Flow<T> = flow {
    emit(read())
    events
        .filter { event -> event is BackendEvent.DataEvent.BatchReceived && event.driveId == drive && event.batchData.any(matches) }
        .collect { emit(read()) }
}

// The longest a comment can be and still fit the encrypted header, at four bytes a code point.
internal const val MAX_COMMENT_CODE_POINTS = 1000

internal fun commentContent(body: String): String =
    OdinSystemSerializer.serialize(PhotoCommentContent(PhotobaseProtocol.CommentVersion, body.truncateToCodePoints(MAX_COMMENT_CODE_POINTS)))

internal fun HomebaseFile.isCommentOn(photoId: Uuid): Boolean =
    fileMetadata.appData.fileType == PhotobaseProtocol.CommentFileType && fileMetadata.appData.groupId == photoId

/**
 * [photoId] is the photo's own id: the server's copy groups by the photo's globalTransitId instead. The server names
 * [self] as the author of our own, which shows as ours.
 */
internal fun HomebaseFile.toPhotoComment(photoId: Uuid, self: OdinId? = null, onServer: Boolean = false): PhotoComment? {
    val appData = fileMetadata.appData
    if (appData.fileType != PhotobaseProtocol.CommentFileType) return null
    val id = appData.uniqueId ?: return null
    val content = parseRecord<PhotoCommentContent>(appData.content, "comment $id")
    return PhotoComment(
        id = id,
        photoId = photoId,
        senderOdinId = (fileMetadata.originalAuthor ?: fileMetadata.senderOdinId)?.takeIf { it != self },
        body = content?.body.orEmpty(),
        userDateMs = sqlUserDateMs(),
        versionTag = fileMetadata.versionTag,
        fileId = fileId.takeIf { onServer },
        reactions = fileMetadata.reactionPreview,
    )
}
