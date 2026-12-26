package id.homebase.core.ui.screens.feed

import id.homebase.api.sync.FirstSync
import id.homebase.api.sync.onceRead
import id.homebase.core.config.FEED_APP
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.core.ui.screens.privatedrive.AppSetUp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.FailureKind
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.serverReason
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.common.OdinId
import id.homebase.api.sync.DriveSyncManager
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.core.contacts.ContactService
import id.homebase.chat.services.sticker.StickerStream
import id.homebase.core.feed.services.ChannelPostQueryService
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.toUuidOrNull
import id.homebase.core.ui.navigation.Route
import id.homebase.core.feed.services.FeedPostSenderService
import id.homebase.core.feed.services.FeedTimelineService
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.core.feed.services.PostCommentsService
import id.homebase.core.feed.services.CanReact
import id.homebase.core.feed.services.FeedPermissionService
import id.homebase.core.feed.services.PostReactionService
import id.homebase.api.reporting.ReportingUrlProvider
import id.homebase.core.feed.services.authorOdinId
import id.homebase.core.feed.services.emojiCounts
import id.homebase.core.feed.services.isAuthoredBy
import id.homebase.core.feed.services.threadRootId
import id.homebase.core.feed.services.threadRootIn
import id.homebase.core.feed.services.withOwnReactions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

private const val TAG = "PostDetailViewModel"
private const val CommentOwnReadLimit = 30

// The root's gtid is read when Reply is tapped, with the root on screen: by send time a reload may have dropped it.
private data class ReplyTarget(val comment: PostCommentItem, val rootGlobalTransitId: Uuid?)

// Sourced from the live timeline, not a DB re-query, so an edit replaying from another device re-renders for free.
class PostDetailViewModel(
    private val postId: Uuid,
    private val timelineService: FeedTimelineService,
    private val commentsService: PostCommentsService,
    private val reactionService: PostReactionService,
    private val senderService: FeedPostSenderService,
    private val credentialsManager: CredentialsManager,
    private val contactService: ContactService,
    private val stickerStream: StickerStream,
    private val ownerSession: OwnerSessionRepository,
    private val reportingUrlProvider: ReportingUrlProvider,
    private val permissionService: FeedPermissionService,
    private val driveSyncManager: DriveSyncManager,
    private val driveActivation: OptionalDriveActivation,
    private val channelPostQueryService: ChannelPostQueryService,
    val setUp: AppSetUp,
    private val origin: PostOrigin? = null,
) : ViewModel() {


    private val _selfOdinId = MutableStateFlow<OdinId?>(null)
    private val _replyTarget = MutableStateFlow<ReplyTarget?>(null)

    // Our own posts only: the group-reactions endpoint targets our own identity, so on a followed
    // post it reads our feed-drive copy and undercounts. Someone else's post trusts the header.
    private val _liveReactionSummary = MutableStateFlow<ReactionSummary?>(null)

    private val _canReact = MutableStateFlow<CanReact?>(null)

    // localAppData.localReactions is written only by the local optimistic writer and is null on every post header.
    private val _ownReactions = MutableStateFlow<List<String>?>(null)

    // Folded so the aux combine below stays on the typed 5-arg overload.
    private val _postAux = combine(_liveReactionSummary, _canReact, _ownReactions, ::Triple)

    private val reactors = ReactorsSheet(viewModelScope)

    private val commentOwnRequested = mutableSetOf<Uuid>()

    private val _events = MutableSharedFlow<PostDetailEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<PostDetailEvent> = _events.asSharedFlow()

    // Outlives the feed's side pane, which full-screen media swaps out of the composition.
    val commentDraft = CommentDraft()

    // A null post BEFORE the first timeline emission and the stored lookup is "still loading"; after both, "not found".
    private val _timelineEmitted = MutableStateFlow(false)

    // A notification tap names the post by globalTransitId or fileId; it can sit past the loaded pages or not be synced yet.
    private val _storedPost = MutableStateFlow<FeedPostItem?>(null)
    private val _storedLookupDone = MutableStateFlow(false)
    private val _authorRead = MutableStateFlow(AuthorRead())
    private val _firstSync = MutableStateFlow(driveActivation.firstSyncNow(FEED_APP))
    private var lookUpJob: Job? = null

    private fun FeedPostItem.isThePost() = id == postId || globalTransitId == postId || fileId == postId

    private fun findPost(feed: List<FeedPostItem>): FeedPostItem? =
        feed.firstOrNull { it.isThePost() } ?: _storedPost.value

    private val _post: Flow<FeedPostItem?> =
        combine(timelineService.timeline, _storedPost) { feed, _ -> findPost(feed) }

    init {
        timelineService.start()
        lookUpJob = viewModelScope.launch { lookUp() }
        viewModelScope.launch {
            // Without Feed's sign-in no sync of its drives starts.
            combine(driveActivation.firstSync(FEED_APP), setUp.needsSetUp) { sync, needs -> if (needs && sync == FirstSync.Running) FirstSync.NotMounted else sync }
                .onceRead(_firstSync.value) { if (_storedPost.value == null) _storedPost.value = timelineService.findStoredPost(postId) }
                .collect { _firstSync.value = it }
        }
        // A refresh drops posts past the first page too, so only the store can tell a delete from that.
        viewModelScope.launch {
            var inFeed = false
            timelineService.timeline.collect { feed ->
                val nowInFeed = feed.any { it.isThePost() }
                if (inFeed && !nowInFeed) {
                    val stored = timelineService.findStoredPost(postId)
                    _storedPost.value = stored
                    if (stored == null) _events.tryEmit(PostDetailEvent.PostGone)
                }
                inFeed = nowInFeed
            }
        }
        // Idempotent — hydrate contact/connection streams so author names resolve here too.
        contactService.start()
        // The sticker tray's StickerStream preload is dropped on session-restore launches (an
        // AuthConnectionCoordinator race); start() is idempotent, so calling it here keeps the tray working.
        stickerStream.start()
        // Reload whenever a sync batch bumps the header's reaction preview or replaces the file.
        viewModelScope.launch {
            combine(_post.filterNotNull(), _selfOdinId.filterNotNull()) { post, self -> post.takeIf { it.isAuthoredBy(self) } }
                .filterNotNull()
                .distinctUntilChanged { a, b ->
                    a.fileId == b.fileId && a.reactionPreview == b.reactionPreview
                }
                .collect { post -> loadLiveReactions(post) }
        }
        // Keyed on fileId so it runs once per post: re-reading on every header bump would race the
        // outbox send and flick the heart back off before it lands.
        viewModelScope.launch {
            _post.filterNotNull()
                .distinctUntilChangedBy { it.fileId }
                .collect { post -> readOwnReactions(post) }
        }
        viewModelScope.launch {
            combine(
                _post.filterNotNull().distinctUntilChangedBy {
                    listOf(it.driveId, it.channelId, it.authorOdinId, it.reactAccess)
                },
                permissionService.forgotten,
            ) { post, _ -> post }
                .collect { post -> _canReact.value = permissionService.canReact(post) }
        }
        viewModelScope.launch {
            val self = credentialsManager.getActiveCredentials()?.domain
            _selfOdinId.value = self
        }
        viewModelScope.launch {
            // Reads that failed on Feed's missing sign-in; a read that worked, or a local flip, stays.
            setUp.signedIn.drop(1).filter { it }.collect {
                if (_authorRead.value.failure != null) retryLoad()
                val post = _post.first() ?: return@collect
                if (_ownReactions.value == null) readOwnReactions(post)
                if (_liveReactionSummary.value == null && _selfOdinId.value?.let(post::isAuthoredBy) == true) loadLiveReactions(post)
            }
        }
    }

    private suspend fun lookUp() {
        if (findPost(timelineService.timeline.value) == null) {
            _storedPost.value = timelineService.findStoredPost(postId)
                ?: if (origin != null) {
                    fetchFromAuthor(origin)
                } else {
                    timelineService.syncUntilStored(postId, 15.seconds, driveSyncManager::syncDrive)
                }
        }
        _storedLookupDone.value = true
    }

    private suspend fun readOwnReactions(post: FeedPostItem) {
        // Nobody reacted ⇒ neither did we; never pay for a roster read on a bare post.
        if (post.reactionPreview?.reactions.isNullOrEmpty()) {
            _ownReactions.compareAndSet(null, emptyList())
            return
        }
        val own = runCatching { reactionService.ownReactions(post) }
            .onFailure {
                Logger.w(throwable = it, tag = TAG) {
                    "ownReactions read failed for post=$postId: ${it.message}"
                }
            }
            .getOrNull()
        // A heart tapped during the read is newer than the server's roster, which lacks the queued send.
        _ownReactions.compareAndSet(null, own)
    }

    fun retryLoad() {
        if (_firstSync.value is FirstSync.Failed) viewModelScope.launch { driveActivation.syncAgain(FEED_APP) }
        if (lookUpJob?.isActive == true) return
        _authorRead.value = AuthorRead()
        _storedLookupDone.value = false
        lookUpJob = viewModelScope.launch { lookUp() }
    }

    private suspend fun fetchFromAuthor(origin: PostOrigin): FeedPostItem? =
        try {
            channelPostQueryService.getPostFromAuthor(origin.author, origin.channelId, postId).also {
                _authorRead.value = if (it == null) {
                    AuthorRead(failure = PostLoadFailure(origin.author, kind = null, reason = null))
                } else {
                    AuthorRead(loaded = true)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(throwable = e, tag = TAG) { "post $postId from ${origin.author} channel=${origin.channelId} failed: ${e.message}" }
            _authorRead.value = AuthorRead(failure = PostLoadFailure(origin.author, FailureKind.of(e), e.serverReason()))
            null
        }

    // Folded so the main combine stays on the typed 5-arg overload.
    private val _detailAux = combine(
        _selfOdinId,
        reactors.state,
        namesWithYou(contactService, ownerSession),
        _postAux,
        _authorRead,
    ) { self, sheet, names, (liveReactions, canReact, ownReactions), authorRead ->
        DetailAux(self, sheet, names, liveReactions, canReact, ownReactions, authorRead)
    }

    // Needs the resolved post, not just [postId]: routing a peer comment read wants author/channel/globalTransitId.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val _comments: Flow<List<PostCommentItem>?> = _post.filterNotNull()
        .distinctUntilChangedBy {
            listOf(it.id, it.senderOdinId, it.globalTransitId, it.channelId)
        }
        .combine(setUp.signedIn) { post, _ -> post }
        .flatMapLatest { post ->
            commentsService.commentsFor(post).onEach { it?.let { comments -> resolveCommentOwnReactions(post, comments) } }
        }
        .onStart { emit(null) }
        .combine(reactionService.commentOwnReactions) { comments, own -> comments?.map { it.withOwnReactions(own[it.id]) } }

    val uiState: StateFlow<PostDetailUiState> = combine(
        _post.onEach { _timelineEmitted.value = true },
        _comments,
        _replyTarget,
        _detailAux,
        combine(_timelineEmitted, _storedLookupDone, _firstSync) { emitted, looked, sync -> (emitted && looked) to sync },
    ) { postRaw, comments, replyTarget, aux, (lookedUp, firstSync) ->
        // Live tallies are trustworthy on OUR OWN post only — see [_liveReactionSummary]. A feed
        // reference's header preview is kept accurate by the author's distribution, so it wins elsewhere.
        val useLiveReactions = postRaw != null && postRaw.isAuthoredBy(aux.self)
        val post = postRaw?.copy(
            reactionPreview = aux.liveReactions
                ?.takeIf { useLiveReactions && it.reactions.isNotEmpty() }
                ?: postRaw.reactionPreview,
            commentCount = comments?.size ?: postRaw.commentCount,
        )?.withOwnReactions(aux.ownReactions)
        val missing = missingPost(lookedUp, fromAuthor = origin != null, firstSync).takeIf { post == null }
        PostDetailUiState(
            post = post,
            comments = comments.orEmpty(),
            isLoadingComments = comments == null,
            isLoading = missing == FirstSync.Running,
            syncFailure = missing as? FirstSync.Failed,
            replyingTo = replyTarget?.comment,
            selfOdinId = aux.self,
            displayNames = aux.displayNames,
            reactorsSheet = aux.reactors.list,
            isReactorsLoading = aux.reactors.loading,
            reactorsCounts = aux.reactors.counts,
            reactorsFailure = aux.reactors.failure,
            canReact = aux.canReact,
            errorMessage = null,
            loadFailure = aux.authorRead.failure.takeIf { post == null },
            // Once the post is in the timeline, that copy wins and comments open; a copy past its loaded pages doesn't.
            readFromAuthor = aux.authorRead.loaded && postRaw != null && postRaw === _storedPost.value,
            webLink = origin?.webLink,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        // Before the first lookup the post is unknown, not missing.
        PostDetailUiState(isLoading = true),
    )


    // Before Set up, Feed's writes would wait on its missing sign-in while looking done.
    private fun heldForSetUp(): Boolean = setUp.needsSetUp.value.also { if (it) _events.tryEmit(PostDetailEvent.NeedsSetUp) }

    fun postComment(text: String, attachment: AttachmentInput?) {
        val body = text.trim()
        if (body.isEmpty() && attachment == null) return
        if (heldForSetUp()) return
        // Taken now, not when the upload returns, so a Reply tapped meanwhile keeps its own target.
        val target = _replyTarget.getAndUpdate { null }
        viewModelScope.launch {
            try {
                commentsService.postComment(
                    postId = findPost(timelineService.timeline.value)?.id ?: postId,
                    body = body,
                    attachment = attachment,
                    replyToCommentId = target?.comment?.threadRootId,
                    replyToGlobalTransitId = target?.rootGlobalTransitId,
                )
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "postComment failed: ${e.message}" }
                _events.tryEmit(PostDetailEvent.ShowSnackbar(e.message))
            }
        }
    }

    fun startReply(comment: PostCommentItem) {
        _replyTarget.value = ReplyTarget(comment, comment.threadRootIn(uiState.value.comments)?.globalTransitId)
    }

    fun cancelReply() {
        _replyTarget.value = null
    }

    fun editComment(comment: PostCommentItem, newBody: String) {
        val body = newBody.trim()
        if (body.isEmpty() || heldForSetUp()) return
        viewModelScope.launch {
            try {
                commentsService.updateComment(
                    commentUniqueId = comment.id,
                    versionTag = comment.versionTag,
                    body = body,
                )
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "editComment failed: ${e.message}" }
                _events.tryEmit(PostDetailEvent.ShowSnackbar(null))
            }
        }
    }

    fun deleteComment(comment: PostCommentItem) {
        if (heldForSetUp()) return
        viewModelScope.launch {
            try {
                commentsService.removeComment(comment.id)
                _replyTarget.update { target ->
                    target?.takeUnless { it.comment.id == comment.id || it.comment.threadRootId == comment.id }
                }
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "deleteComment failed: ${e.message}" }
                _events.tryEmit(PostDetailEvent.ShowSnackbar(null))
            }
        }
    }


    // Local flip: the header tally only moves once the author redistributes, so nothing else would light this up.
    fun togglePostReaction(emoji: String) {
        val post = uiState.value.post ?: return
        if (heldForSetUp()) return
        val reacted = emoji in flipOwnReaction(emoji).orEmpty()
        viewModelScope.launch {
            try {
                reactionService.toggleReaction(post, emoji, reacted)
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "togglePostReaction failed: ${e.message}" }
                flipOwnReaction(emoji)
                // Null, not e.message: a rejected enqueue throws with internal text; the screen localizes null.
                _events.tryEmit(PostDetailEvent.ShowSnackbar(null))
            }
        }
    }

    private fun flipOwnReaction(emoji: String) = _ownReactions.updateAndGet { current ->
        val held = current.orEmpty()
        if (emoji in held) held - emoji else held + emoji
    }

    fun toggleCommentReaction(comment: PostCommentItem, emoji: String) {
        val post = uiState.value.post ?: return
        if (heldForSetUp()) return
        viewModelScope.launch {
            try {
                reactionService.toggleReaction(post, comment, emoji)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "toggleCommentReaction failed: ${e.message}" }
                _events.tryEmit(PostDetailEvent.ShowSnackbar(null))
            }
        }
    }

    // Capped like the timeline's resolver; a tap reads any comment left unresolved.
    private fun resolveCommentOwnReactions(post: FeedPostItem, comments: List<PostCommentItem>) {
        val pending = comments.filter { !it.reactionPreview?.reactions.isNullOrEmpty() && it.id !in commentOwnRequested }
            .take((CommentOwnReadLimit - commentOwnRequested.size).coerceAtLeast(0))
        if (pending.isEmpty()) return
        commentOwnRequested += pending.map { it.id }
        viewModelScope.launch {
            for (comment in pending) {
                try {
                    reactionService.resolveOwnReactions(post, comment)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    commentOwnRequested -= comment.id
                    Logger.w(throwable = e, tag = TAG) { "comment own-reaction read failed for ${comment.id}: ${e.message}" }
                }
            }
        }
    }

    private fun loadLiveReactions(post: FeedPostItem) {
        viewModelScope.launch {
            runCatching { reactionService.liveReactionSummary(post) }
                .onSuccess { _liveReactionSummary.value = it }
                .onFailure {
                    Logger.w(throwable = it, tag = TAG) { "loadLiveReactions failed: ${it.message}" }
                }
        }
    }

    fun showReactors() {
        val post = uiState.value.post ?: return
        reactors.show(
            counts = post.reactionPreview.emojiCounts(),
            onFailure = { e ->
                Logger.w(throwable = e, tag = TAG) { "showReactors failed for post=${post.id}: ${e.message}" }
            },
        ) { reactionService.reactorItems(post) }
    }

    fun retryReactors() = reactors.retry()

    fun dismissReactors() = reactors.dismiss()

    // [FeedPostItem.driveId] is the channel-drive alias the sender wrote to — the correct channelId to delete against.
    fun deletePost() {
        val post = uiState.value.post ?: return
        viewModelScope.launch {
            try {
                senderService.deletePost(channelId = post.driveId, postUniqueId = post.id)
                _events.tryEmit(PostDetailEvent.NavigateBack)
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "deletePost failed: ${e.message}" }
                _events.tryEmit(PostDetailEvent.ShowSnackbar(e.message))
            }
        }
    }

    fun navigateToAuthor() {
        val author: OdinId = uiState.value.post?.authorOdinId ?: return
        _events.tryEmit(PostDetailEvent.NavigateToAuthor(author))
    }

    // The destination is the author's own config/reporting endpoint, so resolving it is a network call.
    fun reportPost() {
        val author = uiState.value.post?.authorOdinId ?: return
        viewModelScope.launch {
            val url = reportingUrlProvider.reportUrlFor(author)
            _events.tryEmit(if (url != null) PostDetailEvent.OpenReport(url) else PostDetailEvent.OpenReportFailed)
        }
    }
}

private data class DetailAux(
    val self: OdinId?,
    val reactors: ReactorsState,
    val displayNames: Map<OdinId, String>,
    val liveReactions: ReactionSummary?,
    val canReact: CanReact?,
    val ownReactions: List<String>?,
    val authorRead: AuthorRead,
)

/** What the page says without its post: still loading, that Feed's drives couldn't be synced, or, ended, what the look-up found. */
internal fun missingPost(lookedUp: Boolean, fromAuthor: Boolean, firstSync: FirstSync): FirstSync = when {
    // A quoted post may still come from its author, whose failure says more.
    firstSync is FirstSync.Failed && !fromAuthor -> firstSync
    !lookedUp || firstSync == FirstSync.Running -> FirstSync.Running
    else -> FirstSync.Ended
}

// A post read from its author isn't on our drives, where commenting looks its header up.
private data class AuthorRead(val failure: PostLoadFailure? = null, val loaded: Boolean = false)

// A quoted post's author and channel, to read it over peer when it is on none of our drives.
data class PostOrigin(val author: OdinId, val channelId: Uuid, val webLink: String?)

fun Route.PostDetail.origin(): PostOrigin? {
    val author = authorOdinId?.takeIf { OdinId.isValid(it) } ?: return null
    val channel = channelId?.toUuidOrNull() ?: return null
    return PostOrigin(OdinId(author), channel, permalink)
}

// A null [kind] is the author's answer that there is no such post this viewer can see.
data class PostLoadFailure(val author: OdinId, val kind: FailureKind?, val reason: String?)

sealed interface PostDetailEvent {
    data object NavigateBack : PostDetailEvent
    data class ShowSnackbar(val message: String?) : PostDetailEvent
    data class NavigateToAuthor(val odinId: OdinId) : PostDetailEvent

    data class OpenReport(val url: String) : PostDetailEvent
    data object OpenReportFailed : PostDetailEvent
    data object PostGone : PostDetailEvent
    data object NeedsSetUp : PostDetailEvent
}
