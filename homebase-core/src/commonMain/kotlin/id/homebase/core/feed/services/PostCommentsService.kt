package id.homebase.core.feed.services

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.FileStateFilter
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.GlobalTransitIdFileIdentifier
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.TargetDrive
import id.homebase.api.client.drives.files.DeleteFileOverPeerRequest
import id.homebase.api.client.drives.files.DeleteLocalFilesByFileIdRequest
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.upload.FileUpdateInstructionSet
import id.homebase.api.client.drives.upload.SendContents
import id.homebase.api.client.drives.upload.TransitOptions
import id.homebase.api.client.drives.upload.UpdateFileByUniqueIdRequest
import id.homebase.api.client.drives.upload.UpdateFileOverPeerRequest
import id.homebase.api.client.drives.upload.UpdateLocale
import id.homebase.api.client.drives.upload.UpdateManifest
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.QueryBatch
import id.homebase.api.sync.database.enqueued
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.builder.MessageAttachmentBuilder
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.core.config.FEED_APP
import id.homebase.core.config.feedLabeledDrive
import id.homebase.core.settings.SendQualityApp
import id.homebase.core.settings.UserPreferences
import id.homebase.upload.MediaUploadSpec
import id.homebase.upload.UploadOutcome
import id.homebase.upload.UploadService
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlin.uuid.Uuid
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// Threading is one level: a top-level comment has groupId = postId, a reply has groupId = parentCommentId.
@OptIn(ExperimentalEncodingApi::class)
class PostCommentsService(
    private val databaseManager: DatabaseManager,
    private val credentialsManager: CredentialsManager,
    private val eventBus: EventBus,
    private val outboxSync: OutboxSync,
    private val uploadService: UploadService,
    private val optimisticWriter: OptimisticWriter,
    private val fileOps: FileOperationsProvider,
    private val driveQueryProvider: DriveQueryProvider,
    private val scope: CoroutineScope,
    private val userPreferences: UserPreferences,
    private val diskCache: PeerCommentsDiskCache,
    // Feed's sign-in, read again when a start with a locked keychain couldn't.
    private val loadFeedSignIn: suspend () -> Unit = {},
    timeSource: TimeSource = TimeSource.Monotonic,
) {
    private suspend fun query(): DriveQueryProvider = driveQueryProvider.also { loadFeedSignIn() }


    companion object {
        private const val TAG = "PostCommentsService"
        private const val ColdLoadPageSize = 1000
        private const val MaxPendingComments = 200
        // A small memory layer: a public post's thread is also on disk.
        private const val MaxCachedThreads = 10
        // Server comments (Comment file system) never reach us through sync, so a refetch is the only way to see new ones.
        private val PeerCommentsFreshFor = 2.minutes
        private val UnobservedThreadKeptFor = 30.minutes
    }

    // The FeedDrive and the channel drive share the same groupId index, so cold-loading the FeedDrive covers both.
    private val feedDrive = feedLabeledDrive.drive.alias
    private val channelDrive = SystemDriveConstants.publicPostChannelDrive.alias
    private val sourceDrives = setOf(feedDrive, channelDrive)

    private class PerPostState(val postId: Uuid, private val ownPost: Boolean) {
        // Local: own drives, kept live by sync. Peer: the thread's ThreadSource, replaced whole by each refetch.
        val local = mutableMapOf<Uuid, PostCommentItem>()
        var peer = mapOf<Uuid, PostCommentItem>()
            private set
        // Our own post's server copies: a comment of ours written on another device has no local row to act on.
        var serverFiles = mapOf<Uuid, HomebaseFile>()
            private set
        // A refetch can still carry a comment we deleted, until the author's server applies the delete.
        private val deleted = mutableSetOf<Uuid>()

        fun contains(id: Uuid) = id in local || id in peer

        // The server copy routes media and reactions; our file owns the text, the versionTag an edit checks
        // and the threading (older app replies sit under the post on the author's server). A reply whose
        // parent is gone, e.g. deleted by the author, is not shown.
        fun merged(): List<PostCommentItem> {
            // On our own post the local row keeps media and edits; others' reactions only reach the server copy.
            val all = peer + local.mapValues { (id, item) ->
                if (ownPost) return@mapValues peer[id]?.let { item.copy(reactionPreview = it.reactionPreview) } ?: item
                peer[id]?.copy(
                    body = item.body,
                    versionTag = item.versionTag,
                    replyToId = item.replyToId,
                    userDateMs = item.userDateMs,
                ) ?: item
            }
            // An older app reply looks top-level on the web, so a web reply can answer it: thread it under its root.
            return all.values
                .map { c -> c.replyToId?.let(all::get)?.replyToId?.let { root -> c.copy(replyToId = root) } ?: c }
                .filter { it.replyToId == null || it.replyToId in all }
        }

        // The author's server groups a reply under its parent's globalTransitId; the thread nests by id.
        fun replacePeer(fetched: Map<Uuid, PostCommentItem>, files: List<HomebaseFile>) {
            val idByGlobalTransitId = fetched.values.mapNotNull { c -> c.globalTransitId?.let { it to c.id } }.toMap()
            peer = (fetched - deleted).mapValues { (_, c) ->
                c.replyToId?.let(idByGlobalTransitId::get)?.let { c.copy(replyToId = it) } ?: c
            }
            if (ownPost) serverFiles = files.mapNotNull { f -> f.fileMetadata.appData.uniqueId?.let { it to f } }.toMap()
        }

        // The server copy's versionTag is stale once the edit is sent; the next refetch brings the new one.
        fun editPeer(id: Uuid, body: String): Boolean {
            val item = peer[id] ?: return false
            peer = peer + (id to item.copy(body = body))
            serverFiles = serverFiles - id
            return true
        }

        // Sync keeps local entries current, so a database read never replaces one or revives a deleted one.
        fun putLocal(item: PostCommentItem) {
            if (item.id !in deleted) local.getOrPut(item.id) { item }
        }

        fun markDeleted(id: Uuid) {
            deleted += id
        }

        fun remove(id: Uuid): Boolean {
            deleted += id
            val inPeer = id in peer
            if (inPeer) peer -= id
            return local.remove(id) != null || inPeer
        }
        // Null until the cold load finishes, so "no comments yet" is never shown for a thread still loading.
        val flow = MutableStateFlow<List<PostCommentItem>?>(null)
    }

    private val lock = SynchronizedObject()
    private val perPost = CommentThreadCache<PerPostState>(
        timeSource = timeSource,
        maxEntries = MaxCachedThreads,
        freshFor = PeerCommentsFreshFor,
        keepFor = UnobservedThreadKeptFor,
        isObserved = { it.flow.subscriptionCount.value > 0 },
    )
    // Replies whose parent comment hasn't been observed yet, keyed by the reply's groupId. Bounded: a groupId
    // naming a POST the user never opens has no drain at all, so unbounded this leaks a header per synced comment.
    private val pendingByGroupId = mutableMapOf<Uuid, MutableList<HomebaseFile>>()
    private var pendingCount = 0
    private var subscriptionStarted = false

    // Takes the whole post, not just its id: routing a peer cold-load needs its globalTransitId and channel.
    fun commentsFor(post: FeedPostItem): StateFlow<List<PostCommentItem>?> {
        val (state, load) = synchronized(lock) {
            perPost.acquire(post.id, refreshable = post.threadSource() != null) { PerPostState(post.id, ownPost = post.driveId != feedDrive) }
        }
        if (load == CommentThreadCache.Load.None) return state.flow.asStateFlow()
        // A refresh reruns the local pass too: it retries one that failed, and only adds what sync missed.
        scope.launch { loadThread(post, state) }
        if (load == CommentThreadCache.Load.Cold) ensureSubscription()
        return state.flow.asStateFlow()
    }

    private fun ensureSubscription() {
        synchronized(lock) {
            if (subscriptionStarted) return
            subscriptionStarted = true
        }
        scope.launch {
            eventBus.events.collect { event ->
                when (event) {
                    is BackendEvent.SessionEnded -> {
                        reset()
                        diskCache.clear()
                    }
                    is BackendEvent.DataEvent.BatchReceived -> {
                        if (event.driveId !in sourceDrives) return@collect
                        processIncrementalBatch(event.batchData)
                    }
                    else -> {}
                }
            }
        }
    }

    // subscriptionStarted stays set — the collector is app-scoped and re-fills per post.
    fun reset() {
        synchronized(lock) {
            perPost.clear().forEach { it.flow.value = emptyList() }
            pendingByGroupId.clear()
            pendingCount = 0
        }
    }

    /** Caller must hold [lock]. */
    private fun bufferPendingLocked(groupId: Uuid, file: HomebaseFile) {
        pendingByGroupId.getOrPut(groupId) { mutableListOf() }.add(file)
        pendingCount++
        while (pendingCount > MaxPendingComments) {
            val oldest = pendingByGroupId.entries.first()
            oldest.value.removeAt(0)
            pendingCount--
            if (oldest.value.isEmpty()) pendingByGroupId.remove(oldest.key)
        }
    }

    private suspend fun loadThread(post: FeedPostItem, state: PerPostState) {
        val diskGeneration = diskCache.generation
        val localOk = loadLocalComments(post.id, state, startGroupIds = listOf(post.id))
        // Others' comments are only on the server, so the local passes miss them. The disk copy is shown at once
        // and the network refreshes it.
        val source = post.threadSource()
        if (source != null && post.persistsComments && synchronized(lock) { state.peer.isEmpty() }) {
            diskCache.read(post.id)?.let { files ->
                val items = files.toPeerItems(post.id, source, selfOdinId())
                val topLevelIds = synchronized(lock) {
                    state.replacePeer(items, files)
                    state.peer.values.filter { it.replyToId == null }.map { it.id }
                }
                // Our replies to the author's comments: our own rows are grouped under the parent's id.
                if (topLevelIds.isNotEmpty()) loadLocalComments(post.id, state, startGroupIds = topLevelIds)
                emitSorted(state)
            }
        }
        loadPeer(post, state, localOk, diskGeneration)
    }

    // An encrypted post's comments arrive decrypted, so they stay in memory.
    private val FeedPostItem.persistsComments get() = !isEncrypted

    // Our own server copies are read by globalTransitId, the route followed posts' comment photos take on their host.
    private fun List<HomebaseFile>.toPeerItems(postId: Uuid, source: ThreadSource, self: OdinId?): Map<Uuid, PostCommentItem> =
        filterNot { it.isSoftDeleted() }
            .mapNotNull {
                it.toCommentItem(
                    topLevelPostId = postId,
                    driveOwnerOdinId = source.owner ?: self,
                    topLevelGroupId = source.globalTransitId,
                )
            }
            .associateBy { it.id }

    // A null owner is our own drive, whose Comment file system sync never pulls.
    private class ThreadSource(val driveId: Uuid, val owner: OdinId?, val globalTransitId: Uuid)

    // Only the feed drive holds followed posts: our own synced post carries senderOdinId = us, which is no peer.
    private fun FeedPostItem.threadSource(): ThreadSource? {
        if (driveId != feedDrive) return globalTransitId?.let { ThreadSource(driveId, owner = null, it) }
        val (author, gtid) = mediaSource().peer ?: return null
        return ThreadSource(mediaSource().driveId, author, gtid)
    }

    // Returns false when the pass failed, so the thread is reloaded on its next open.
    private suspend fun loadLocalComments(postId: Uuid, state: PerPostState, startGroupIds: List<Uuid>): Boolean {
        try {
            val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return false

            // Two passes: top-level (groupId == postId), then replies (groupId in the discovered comment ids).
            // NEVER call queryBatchAsync with an empty group set — QueryBatch drops an empty groupIdAnyOf and
            // returns every comment on the drive (cross-post leak).
            for (drive in sourceDrives) {
                val seenGroupIds = startGroupIds.toMutableSet()
                var roundGroupIds = startGroupIds
                repeat(2) {
                    if (roundGroupIds.isEmpty()) return@repeat   // nothing to query this pass — skip
                    val result = QueryBatch(identityId).queryBatchAsync(
                        dbm = databaseManager,
                        driveId = drive,
                        noOfItems = ColdLoadPageSize,
                        cursor = null,
                        sortOrder = QueryBatchSortOrder.NewestFirst,
                        sortField = QueryBatchSortField.UserDate,
                        fileSystemType = 0,
                        filetypesAnyOf = listOf(FeedProtocol.CommentFileType),
                        groupIdAnyOf = roundGroupIds,
                        // Deleted rows too: the author's server can still return them until the delete reaches it.
                        fileState = FileStateFilter.All,
                    )
                    val (deletedRows, activeRows) = result.records.partition { it.isSoftDeleted() }
                    val items = activeRows.mapNotNull { it.toCommentItem(topLevelPostId = postId) }
                    val newTopLevelIds = synchronized(lock) {
                        deletedRows.forEach { row -> row.fileMetadata.appData.uniqueId?.let(state::markDeleted) }
                        items.forEach { state.putLocal(it) }
                        state.local.values.filter { it.replyToId == null }.map { it.id }
                    }
                    roundGroupIds = newTopLevelIds.filterNot { it in seenGroupIds }
                    seenGroupIds.addAll(newTopLevelIds)
                }
            }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Cold-load failed for post=$postId: ${e.message}" }
            return false
        }
    }

    // On a refresh the UI keeps showing the cached thread while this runs; local comments are never removed.
    private suspend fun loadPeer(post: FeedPostItem, state: PerPostState, localOk: Boolean, diskGeneration: Int) {
        var loaded = false
        try {
            val peerOk = loadPeerComments(post, state, diskGeneration)
            // Our own replies to the author's comments are grouped under those comments' ids.
            val peerTopLevelIds = synchronized(lock) {
                state.peer.values.filter { it.replyToId == null }.map { it.id }
            }
            val repliesOk = peerTopLevelIds.isEmpty() ||
                loadLocalComments(post.id, state, startGroupIds = peerTopLevelIds)
            loaded = localOk && peerOk && repliesOk
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "Peer comment load failed for post=${post.id}: ${e.message}" }
        } finally {
            synchronized(lock) { perPost.loaded(post.id, state, loaded) }
            emitSorted(state)
        }
    }

    // Comments are the Comment file system (fileType 801), selected by the X-ODIN-FILE-SYSTEM-TYPE header.
    // A failed query keeps what was cached.
    private suspend fun loadPeerComments(post: FeedPostItem, state: PerPostState, diskGeneration: Int): Boolean {
        val source = post.threadSource() ?: return true
        val gtid = source.globalTransitId
        val self = selfOdinId()

        val fetched = mutableMapOf<Uuid, PostCommentItem>()
        val fetchedFiles = mutableListOf<HomebaseFile>()
        val seenGroupIds = mutableSetOf(gtid)
        var roundGroupIds = listOf(gtid)
        repeat(2) {
            if (roundGroupIds.isEmpty()) return@repeat
            val response = try {
                query().queryBatch(
                    driveId = source.driveId,
                    request = QueryBatchRequest(
                        queryParams = FileQueryParams(
                            fileType = listOf(FeedProtocol.CommentFileType),
                            groupId = roundGroupIds,
                        ),
                        resultOptionsRequest = QueryBatchResultOptionsRequest(
                            maxRecords = ColdLoadPageSize,
                            includeMetadataHeader = true,
                            ordering = QueryBatchSortOrder.NewestFirst,
                            sorting = QueryBatchSortField.UserDate,
                        ),
                    ),
                    ownerOdinId = source.owner,
                    fileSystemType = FileSystemType.Comment,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(throwable = e, tag = TAG) {
                    "loadPeerComments: query failed post=${post.id} owner=${source.owner}: ${e.message}"
                }
                return false
            }
            fetchedFiles += response.searchResults
            fetched += response.searchResults.toPeerItems(post.id, source, self)
            val newTopLevelIds = synchronized(lock) { fetched.values + state.local.values }
                .filter { it.replyToId == null }
                .mapNotNull { it.globalTransitId }
            roundGroupIds = newTopLevelIds.filterNot { it in seenGroupIds }
            seenGroupIds.addAll(newTopLevelIds)
        }
        synchronized(lock) { state.replacePeer(fetched, fetchedFiles) }
        if (post.persistsComments) {
            val publicFiles = fetchedFiles.filterNot { it.serverFileIsEncrypted }.map { it.copy(keyHeader = KeyHeader.empty()) }
            diskCache.write(post.id, minOf(post.createdMs, post.userDateMs), publicFiles, diskGeneration)
        }
        return true
    }

    private fun processIncrementalBatch(files: List<HomebaseFile>) {
        val comments = files.filter {
            it.fileMetadata.appData.fileType == FeedProtocol.CommentFileType
        }
        if (comments.isEmpty()) return

        // Emit OUTSIDE the lock.
        val touched = synchronized(lock) {
            val dirty = mutableSetOf<PerPostState>()
            for (file in comments) {
                val groupId = file.fileMetadata.appData.groupId ?: continue
                val uniqueId = file.fileMetadata.appData.uniqueId ?: continue
                val state = perPost[groupId] ?: perPost.values.firstOrNull { it.contains(groupId) }

                if (state == null) {
                    // Owning post not observed yet. Buffer a reply so a later top-level insert can flush it;
                    // a comment whose groupId is an unobserved POST has no drain and just ages out of the cap.
                    if (!file.isSoftDeleted()) {
                        bufferPendingLocked(groupId, file)
                        Logger.d(tag = TAG) {
                            "processIncrementalBatch: buffering comment=$uniqueId with " +
                                "unresolved parent groupId=$groupId"
                        }
                    }
                    continue
                }
                val ownerPostId = state.postId

                if (file.isSoftDeleted()) {
                    if (state.remove(uniqueId)) dirty.add(state)
                    continue
                }
                val item = file.toCommentItem(topLevelPostId = ownerPostId) ?: continue
                state.local[uniqueId] = item
                dirty.add(state)

                if (item.replyToId == null) {
                    val waiting = pendingByGroupId.remove(uniqueId)?.also { pendingCount -= it.size }
                    waiting?.forEach { reply ->
                        val replyId = reply.fileMetadata.appData.uniqueId ?: return@forEach
                        if (reply.isSoftDeleted()) {
                            if (state.remove(replyId)) dirty.add(state)
                        } else {
                            val replyItem = reply.toCommentItem(topLevelPostId = ownerPostId)
                                ?: return@forEach
                            state.local[replyId] = replyItem
                            dirty.add(state)
                        }
                    }
                }
            }
            dirty.toList()
        }
        touched.forEach { emitSorted(it) }
    }

    private fun emitSorted(state: PerPostState) {
        val sorted = synchronized(lock) { state.merged().sortedBy { it.userDateMs } }
        state.flow.value = sorted
    }

    suspend fun postComment(
        postId: Uuid,
        body: String,
        attachment: AttachmentInput? = null,
        replyToCommentId: Uuid? = null,
        // A parent from the author's drive has no local row to read its globalTransitId from.
        replyToGlobalTransitId: Uuid? = null,
        commentUniqueId: Uuid = Uuid.random(),
    ): PostCommentResult {
        // The post header drives target drive, recipients AND encryption. Refuse rather than guess: an
        // unresolved header used to produce an encrypted, recipient-less comment that looked posted but
        // never reached the author.
        val (drive, post) = findOnFeedDrives(postId)
            ?: error("Parent post $postId not found locally; refusing to post a comment")
        val recipients = recipientsFromPost(post)
        val groupId = replyToCommentId ?: postId

        // Deliberate divergence from dotyoucore-js, which forces AutoConnected on every peer-written comment:
        // on a public post that would hide the comment from exactly the audience the post was written for.
        val isPublic = !post.serverFileIsEncrypted
        val isEncrypted = !isPublic
        // Own random key, like the web: odin-core takes a commented-file key (FileKey) only on a SelectiveShare drive.
        val keyHeader = if (isEncrypted) KeyHeader.newRandom16() else KeyHeader.empty()
        // The app holds Comment only on the channel drive; the feed drive grants Read+Write and is owner-only, so a
        // followed post's comment is uploaded to the channel drive (403 on the feed drive otherwise).
        val overPeer = drive == feedDrive
        val uploadDrive = if (overPeer) channelDrive else drive
        val accessControlList = commentAcl(post, isPublic, inheritOwnerOnly = uploadDrive == drive)
        val referencedFile = commentReference(post, replyToCommentId, replyToGlobalTransitId)

        val attachments = listOfNotNull(attachment)
        // Encrypting or staging keeps payload keys and preview thumbs, so they're derived from the plain bundle here.
        val bundle = MessageAttachmentBuilder.build(
            attachments = attachments,
            fileOperationsProvider = fileOps,
            quality = userPreferences.sendQuality(SendQualityApp.Feed),
        ) { _, _ -> FeedProtocol.CommentMediaPayloadKey }

        val isLocalOnly = recipients.isEmpty()
        val mediaKey = bundle.payloads.firstOrNull()?.key
        val content = OdinSystemSerializer.serialize(
            PostCommentContent(
                version = FeedProtocol.CommentVersion,
                body = body,
                mediaPayloadKey = mediaKey,
            )
        )

        val metadata = UploadFileMetadata(
            allowDistribution = !isLocalOnly,
            isEncrypted = isEncrypted,
            accessControlList = accessControlList,
            appData = UploadAppFileMetaData(
                uniqueId = commentUniqueId,
                groupId = groupId,
                fileType = FeedProtocol.CommentFileType,
                userDate = UnixTimeUtc.now().milliseconds,
                content = content,
                previewThumbnail = bundle.previewThumbs.minByOrNull { it.pixelWidth },
            ),
            referencedFile = referencedFile,
        )

        // The Comment writer refuses a groupId. [metadata] keeps it for the optimistic row, which stays Standard
        // so the local thread (indexed by groupId) renders; its referencedFile marks it as a Comment file.
        val uploadMetadata = metadata.copy(appData = metadata.appData.copy(groupId = null))

        val transit = TransitOptions(
            recipients = recipients,
            sendContents = SendContents.All,
            useAppNotification = false,
            remoteTargetDrive = if (isLocalOnly) null else referencedFile.targetDrive,
        )

        val outcome = uploadService.upload(
            MediaUploadSpec(
                driveId = uploadDrive,
                uniqueId = commentUniqueId,
                keyHeader = keyHeader,
                bundle = bundle,
                metadata = uploadMetadata,
                optimisticMetadata = metadata,
                transit = transit,
                originalRecipientCount = recipients.size,
                requestFileSystemType = FileSystemType.Comment,
                overPeer = overPeer,
                app = if (overPeer) FEED_APP.slug else null,
            ),
            scope = scope,
        )
        if (outcome !is UploadOutcome.Enqueued) {
            error("Failed to enqueue comment for upload (outbox: $outcome)")
        }

        Logger.d(tag = TAG) {
            "postComment: enqueued comment=$commentUniqueId groupId=$groupId encrypted=$isEncrypted"
        }
        return PostCommentResult(uniqueId = commentUniqueId)
    }

    /** AES key reused, empty manifest, replaceEnqueue — mirrors Moments. */
    suspend fun updateComment(
        commentUniqueId: Uuid,
        versionTag: Uuid?,
        body: String,
    ): PostCommentResult {
        val localRow = findCommentLocally(commentUniqueId)
        val known = localRow ?: serverCopy(commentUniqueId)
        // Resolve against the OWNING POST (hop a reply's groupId), never the parent commenter, so an edit to
        // a public comment stays unencrypted/Anonymous.
        val owningPost = owningPostOf(commentUniqueId, known?.second?.fileMetadata?.appData?.groupId ?: commentUniqueId)
        if (owningPost?.first == feedDrive) {
            updateOnAuthorsServer(commentUniqueId, authorsComment(commentUniqueId, owningPost.second, localRow), body)
            return PostCommentResult(uniqueId = commentUniqueId)
        }
        val (drive, existing) = known ?: throw IllegalArgumentException("comment not found: $commentUniqueId")
        if (versionTag == null) error("comment $commentUniqueId has no versionTag yet")
        if (existing.fileMetadata.versionTag != versionTag) error("VersionTag mismatch")

        val groupId = existing.fileMetadata.appData.groupId
            ?: throw IllegalStateException("comment $commentUniqueId missing groupId")
        val (postDrive, post) = owningPost
            ?: error("Owning post for comment $commentUniqueId not found locally; refusing to edit")
        val recipients = recipientsFromPost(post)
        val isLocalOnly = recipients.isEmpty()

        val isPublic = !post.serverFileIsEncrypted
        val isEncrypted = !isPublic
        val keyHeader = if (isEncrypted) {
            existing.keyHeader.withNewIv()
        } else {
            KeyHeader.empty()
        }
        val accessControlList = commentAcl(post, isPublic, inheritOwnerOnly = drive == postDrive)

        val content = editedContent(existing, body)

        val metadata = UploadFileMetadata(
            allowDistribution = !isLocalOnly,
            isEncrypted = isEncrypted,
            accessControlList = accessControlList,
            versionTag = versionTag,
            appData = UploadAppFileMetaData(
                uniqueId = commentUniqueId,
                groupId = groupId,
                fileType = FeedProtocol.CommentFileType,
                userDate = existing.fileMetadata.appData.userDate,
                content = content,
                previewThumbnail = existing.fileMetadata.appData.previewThumbnail,
            ),
            referencedFile = existing.fileMetadata.referencedFile,
        )
        val uploadMetadata = if (existing.isCommentFile) metadata.copy(appData = metadata.appData.copy(groupId = null)) else metadata

        val request = UpdateFileByUniqueIdRequest(
            driveId = drive,
            uniqueId = commentUniqueId,
            keyHeader = keyHeader,
            instructions = FileUpdateInstructionSet(
                transferIv = ByteArrayUtil.getRndByteArray(16),
                locale = UpdateLocale.Local,
                recipients = recipients,
                manifest = UpdateManifest.build(
                    payloads = null,
                    toDeletePayloads = null,
                    thumbnails = null,
                    generatePayloadIv = false,
                ),
                useAppNotification = false,
                appNotificationOptions = null,
            ),
            metadata = if (isEncrypted) uploadMetadata.encryptContent(keyHeader) else uploadMetadata,
            payloads = emptyList(),
            thumbnails = emptyList(),
            fileSystemType = existing.commentFileSystem,
        )

        val enqueued = outboxSync.replaceEnqueue(request)
        if (!enqueued.enqueued) error("Failed to enqueue comment update (outbox: $enqueued)")

        if (localRow == null) {
            updateThreads { it.editPeer(commentUniqueId, body) }
            return PostCommentResult(uniqueId = commentUniqueId)
        }
        try {
            optimisticWriter.writeUpdate(
                driveId = drive,
                keyHeader = keyHeader,
                unecryptedMetadata = metadata,
            )
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) {
                "updateComment: optimistic write failed (non-fatal) comment=$commentUniqueId"
            }
        }

        return PostCommentResult(uniqueId = commentUniqueId)
    }

    suspend fun removeComment(commentUniqueId: Uuid) {
        val localRow = findCommentLocally(commentUniqueId)
        val known = localRow ?: serverCopy(commentUniqueId)
        val owningPost = owningPostOf(commentUniqueId, known?.second?.fileMetadata?.appData?.groupId ?: commentUniqueId)
        if (owningPost?.first == feedDrive) {
            removeOnAuthorsServer(commentUniqueId, authorsComment(commentUniqueId, owningPost.second, localRow))
            return
        }
        val (drive, existing) = known ?: run {
            Logger.w(tag = TAG) { "removeComment: comment $commentUniqueId not found" }
            return
        }
        val recipients = existing.fileMetadata.appData.groupId?.let { recipientsFromPost(owningPost?.second) }.orEmpty()

        if (localRow != null) {
            optimisticWriter.deleteFile(
                drive, commentUniqueId, recipients.ifEmpty { null }, fileSystemType = existing.commentFileSystem,
            )
            return
        }
        val request = DeleteLocalFilesByFileIdRequest(
            driveId = drive,
            fileIds = listOf(existing.fileId),
            recipients = recipients.ifEmpty { null },
            fileSystemType = existing.commentFileSystem,
        )
        val enqueued = outboxSync.tryEnqueue(request)
        if (!enqueued.enqueued) error("Failed to enqueue comment delete (outbox: $enqueued)")
        updateThreads { it.remove(commentUniqueId) }
    }

    // A comment on someone else's post is its author's file; ours is only a placeholder, which a local route never gets past.
    private class AuthorsComment(
        val author: OdinId,
        val channel: TargetDrive,
        val placeholder: Pair<Uuid, HomebaseFile>?,
        val globalTransitId: Uuid?,
        val outboxDrive: Uuid,
    )

    private suspend fun authorsComment(commentUniqueId: Uuid, post: HomebaseFile, localRow: Pair<Uuid, HomebaseFile>?): AuthorsComment {
        val author = recipientsFromPost(post).singleOrNull() ?: error("post of comment $commentUniqueId names no author")
        val globalTransitId = localRow?.second?.fileMetadata?.globalTransitId
            ?: synchronized(lock) { perPost.values.firstNotNullOfOrNull { it.peer[commentUniqueId]?.globalTransitId } }
        return AuthorsComment(author, channelOf(post), localRow, globalTransitId, localRow?.first ?: channelDrive)
    }

    private suspend fun updateOnAuthorsServer(commentUniqueId: Uuid, comment: AuthorsComment, body: String) {
        val gtid = comment.globalTransitId ?: error("comment $commentUniqueId hasn't reached ${comment.author} yet")
        val mediaPayloadKey = comment.placeholder?.second?.mediaPayloadKey
            ?: synchronized(lock) { perPost.values.firstNotNullOfOrNull { it.peer[commentUniqueId] } }?.mediaPayloadKey
        val request = UpdateFileOverPeerRequest(
            driveId = comment.outboxDrive,
            uniqueId = commentUniqueId,
            owner = comment.author,
            remoteDriveId = comment.channel.alias,
            globalTransitId = gtid,
            content = commentContent(body, mediaPayloadKey),
            fileSystemType = FileSystemType.Comment,
            app = FEED_APP.slug,
        )
        val enqueued = outboxSync.replaceEnqueue(request)
        if (!enqueued.enqueued) error("Failed to enqueue comment update (outbox: $enqueued)")
        updateThreads { it.editPeer(commentUniqueId, body) }
        val (drive, placeholder) = comment.placeholder ?: return
        try {
            optimisticWriter.writeUpdate(
                driveId = drive,
                keyHeader = placeholder.keyHeader,
                unecryptedMetadata = UploadFileMetadata(
                    allowDistribution = true,
                    isEncrypted = placeholder.serverFileIsEncrypted,
                    accessControlList = placeholder.serverMetadata.accessControlList,
                    appData = placeholder.editedAppData(body),
                    referencedFile = placeholder.fileMetadata.referencedFile,
                ),
            )
        } catch (e: Exception) {
            Logger.e(throwable = e, tag = TAG) { "updateComment: placeholder write failed (non-fatal) comment=$commentUniqueId" }
        }
    }

    private suspend fun removeOnAuthorsServer(commentUniqueId: Uuid, comment: AuthorsComment) {
        val placeholderDrive = comment.placeholder?.first
        val globalTransitId = comment.globalTransitId ?: run {
            // A send never tried is cancelled, which is the whole delete; one still queued may land, so it waits.
            if (placeholderDrive != null && outboxSync.isUntriedCreate(placeholderDrive, commentUniqueId)) {
                check(optimisticWriter.removeOptimisticFile(placeholderDrive, commentUniqueId)) { "comment $commentUniqueId is being sent" }
                updateThreads { it.remove(commentUniqueId) }
                return
            }
            check(placeholderDrive == null || outboxSync.pendingUploadType(placeholderDrive, commentUniqueId) == null) {
                "comment $commentUniqueId is being sent; delete it once it's there"
            }
            // Its send may have ended since the comment was read, keeping the gtid it got.
            findCommentLocally(commentUniqueId)?.second?.fileMetadata?.globalTransitId
                // Over with no gtid kept: dropped, or its answer lost. The author's copy, if any, has our uniqueId.
                ?: comment.globalTransitIdOnAuthorsServer(commentUniqueId) ?: run {
                if (placeholderDrive != null) optimisticWriter.removeOptimisticFile(placeholderDrive, commentUniqueId)
                updateThreads { it.remove(commentUniqueId) }
                return
            }
        }
        val request = DeleteFileOverPeerRequest(
            driveId = comment.outboxDrive,
            uniqueId = commentUniqueId,
            owner = comment.author,
            file = GlobalTransitIdFileIdentifier(globalTransitId = globalTransitId, targetDrive = comment.channel),
            fileSystemType = FileSystemType.Comment,
            app = FEED_APP.slug,
        )
        val enqueued = outboxSync.replaceEnqueue(request)
        if (!enqueued.enqueued) error("Failed to enqueue comment delete (outbox: $enqueued)")
        if (placeholderDrive != null) optimisticWriter.writeDeleteAlreadyQueued(placeholderDrive, commentUniqueId)
        updateThreads { it.remove(commentUniqueId) }
    }

    private suspend fun AuthorsComment.globalTransitIdOnAuthorsServer(commentUniqueId: Uuid): Uuid? =
        query().queryBatch(
            driveId = channel.alias,
            request = QueryBatchRequest(
                queryParams = FileQueryParams(fileType = listOf(FeedProtocol.CommentFileType), clientUniqueIdAtLeastOne = listOf(commentUniqueId)),
                resultOptionsRequest = QueryBatchResultOptionsRequest(maxRecords = 1, includeMetadataHeader = true),
            ),
            ownerOdinId = author,
            fileSystemType = FileSystemType.Comment,
        ).searchResults.firstOrNull()?.fileMetadata?.globalTransitId

    private fun HomebaseFile.editedAppData(body: String): UploadAppFileMetaData = with(fileMetadata.appData) {
        UploadAppFileMetaData(
            uniqueId = uniqueId,
            tags = tags,
            fileType = fileType,
            dataType = dataType,
            groupId = groupId,
            userDate = userDate,
            content = editedContent(this@editedAppData, body),
            previewThumbnail = previewThumbnail,
        )
    }

    private val HomebaseFile.mediaPayloadKey: String?
        get() = fileMetadata.appData.content
            ?.let { runCatching { OdinSystemSerializer.deserialize<PostCommentContent>(it) }.getOrNull() }
            ?.mediaPayloadKey

    private fun commentContent(body: String, mediaPayloadKey: String?): String =
        OdinSystemSerializer.serialize(PostCommentContent(body = body, mediaPayloadKey = mediaPayloadKey))

    private fun editedContent(existing: HomebaseFile, body: String): String = commentContent(body, existing.mediaPayloadKey)

    private fun serverCopy(commentUniqueId: Uuid): Pair<Uuid, HomebaseFile>? =
        synchronized(lock) { perPost.values.firstNotNullOfOrNull { it.serverFiles[commentUniqueId] } }
            ?.let { it.driveId to it }

    private fun updateThreads(change: (PerPostState) -> Boolean) {
        synchronized(lock) { perPost.values.filter(change).toList() }.forEach(::emitSorted)
    }


    private suspend fun selfOdinId() = credentialsManager.getActiveCredentials()?.domain

    private suspend fun findCommentLocally(commentUniqueId: Uuid): Pair<Uuid, HomebaseFile>? {
        val credentials = credentialsManager.requireActiveCredentials()
        for (drive in sourceDrives) {
            val file = databaseManager.driveMainIndex.selectHomebaseFileByUnique(
                credentials.getIdentityId(), drive, commentUniqueId,
            )
            if (file != null) return drive to file
        }
        return null
    }

    // An owner-only drive rejects any file whose ACL is not Owner, whatever the post's encryption flag says.
    // Only a synced post (versionTag set) carries the server's ACL; an optimistic row defaults to Owner.
    private fun commentAcl(post: HomebaseFile, isPublic: Boolean, inheritOwnerOnly: Boolean = true) = AccessControlList(
        requiredSecurityGroup = when {
            inheritOwnerOnly && post.fileMetadata.versionTag != null &&
                post.serverMetadata.accessControlList?.requiredSecurityGroup
                    .equals(SecurityGroupType.Owner.value, ignoreCase = true) -> SecurityGroupType.Owner.value
            isPublic -> SecurityGroupType.Anonymous.value
            else -> SecurityGroupType.AutoConnected.value
        },
    )

    // A comment is addressed by the globalTransitId of the file it answers: the parent comment for a reply once it
    // has one, else the post. The channel drive is read from the post's own content, since a followed post
    // sits on our feed drive.
    private suspend fun commentReference(
        post: HomebaseFile,
        replyToCommentId: Uuid?,
        replyToGlobalTransitId: Uuid?,
    ): GlobalTransitIdFileIdentifier {
        val postGlobalTransitId = post.fileMetadata.globalTransitId
            ?: error("Post has no globalTransitId yet; refusing to write a comment the web cannot see")
        val parentGlobalTransitId = replyToGlobalTransitId
            ?: replyToCommentId?.let { findOnFeedDrives(it)?.second?.fileMetadata?.globalTransitId }
        return GlobalTransitIdFileIdentifier(
            globalTransitId = parentGlobalTransitId ?: postGlobalTransitId,
            targetDrive = channelOf(post),
        )
    }

    private fun channelOf(post: HomebaseFile): TargetDrive {
        val channel = post.fileMetadata.appData.content
            ?.let { runCatching { OdinSystemSerializer.deserialize<PostContent>(it).channelId }.getOrNull() }
            ?.let { runCatching { Uuid.parse(it) }.getOrNull() }
            ?: post.driveId
        return TargetDrive(alias = channel, type = FeedProtocol.ChannelDriveType)
    }

    private val HomebaseFile.commentFileSystem get() = if (isCommentFile) FileSystemType.Comment else null

    private suspend fun findOnFeedDrives(id: Uuid): Pair<Uuid, HomebaseFile>? {
        for (drive in sourceDrives) {
            readPostHeader(drive, id)?.let { return drive to it }
        }
        return null
    }

    // [id] is a uniqueId for our own files, but a followed post is aggregated with NO uniqueId and falls back
    // to its globalTransitId — so the uniqueId select can never hit it.
    private suspend fun readPostHeader(drive: Uuid, id: Uuid): HomebaseFile? {
        val identityId = credentialsManager.requireActiveCredentials().getIdentityId()
        val index = databaseManager.driveMainIndex
        index.selectHomebaseFileByUnique(identityId, drive, id)?.let { return it }
        return index.selectByIdentityAndDriveAndGlobal(identityId, drive, id)
            ?.let { OdinSystemSerializer.deserialize<HomebaseFile>(it.jsonHeader) }
    }

    // The thread a comment was shown in names its post, also when its parent is only on the author's drive.
    private suspend fun owningPostOf(commentUniqueId: Uuid, groupId: Uuid): Pair<Uuid, HomebaseFile>? =
        synchronized(lock) { perPost.values.firstOrNull { it.contains(commentUniqueId) }?.postId }
            ?.let { findOnFeedDrives(it) }
            ?: resolveOwningPost(groupId)

    // groupId is either the post id (top-level) or a parent COMMENT id (a reply); hop the reply to the post so
    // recipients/encryption always resolve against the post. The two can sit on different feed drives.
    private suspend fun resolveOwningPost(groupId: Uuid): Pair<Uuid, HomebaseFile>? {
        val direct = findOnFeedDrives(groupId) ?: return null
        if (direct.second.fileMetadata.appData.fileType == FeedProtocol.CommentFileType) {
            val parentGroupId = direct.second.fileMetadata.appData.groupId ?: return null
            return findOnFeedDrives(parentGroupId)
        }
        return direct
    }

    // Use originalAuthor first: on a follower's copy the server STRIPS senderOdinId, so resolving from it alone
    // yields empty recipients and the comment never reaches the author. Own posts are distributed by the server.
    private suspend fun recipientsFromPost(post: HomebaseFile?): List<OdinId> {
        if (post == null) return emptyList()
        val self = selfOdinId()
        val author = post.fileMetadata.originalAuthor ?: post.fileMetadata.senderOdinId
        return listOfNotNull(author).filterNot { it == self }
    }
}

data class PostCommentResult(val uniqueId: Uuid)
