package id.homebase.core.ui.screens.feed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.common.OdinId
import id.homebase.api.sync.DriveSyncManager
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.convo.contact.ContactService
import id.homebase.chat.services.sticker.StickerStream
import id.homebase.core.feed.services.FeedPostItem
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
import id.homebase.core.feed.services.withOwnReactions
import id.homebase.core.widget.ReactionDisplayItem
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

private const val TAG = "PostDetailViewModel"
private const val CommentOwnReadLimit = 30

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
    private val contactInfo: ContactInfoGateway,
    private val reportingUrlProvider: ReportingUrlProvider,
    private val permissionService: FeedPermissionService,
    private val driveSyncManager: DriveSyncManager,
) : ViewModel() {

    private val _selfOdinId = MutableStateFlow<OdinId?>(null)
    private val _selfName = MutableStateFlow<String?>(null)
    private val authorNames = FeedAuthorNames(viewModelScope, contactInfo)
    private val _replyingTo = MutableStateFlow<PostCommentItem?>(null)

    // Our own posts only: the group-reactions endpoint targets our own identity, so on a followed
    // post it reads our feed-drive copy and undercounts. Someone else's post trusts the header.
    private val _liveReactionSummary = MutableStateFlow<ReactionSummary?>(null)

    private val _canReact = MutableStateFlow<CanReact?>(null)

    // localAppData.localReactions is written only by the local optimistic writer and is null on every post header.
    private val _ownReactions = MutableStateFlow<List<String>?>(null)

    // Folded so the aux combine below stays on the typed 5-arg overload.
    private val _postAux = combine(_liveReactionSummary, _canReact, _ownReactions, ::Triple)

    private val _reactors = MutableStateFlow(ReactorsState())

    // A followed post's comments live on the author's drive, so no local row carries our reaction to them.
    private val _commentOwnReactions = MutableStateFlow<Map<Uuid, List<String>>>(emptyMap())
    private val commentOwnRequested = mutableSetOf<Uuid>()
    private val commentTapReads = mutableSetOf<Uuid>()

    private val _events = MutableSharedFlow<PostDetailEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<PostDetailEvent> = _events.asSharedFlow()

    // A null post BEFORE the first timeline emission and the stored lookup is "still loading"; after both, "not found".
    private val _timelineEmitted = MutableStateFlow(false)

    // A notification tap names the post by globalTransitId or fileId; it can sit past the loaded pages or not be synced yet.
    private val _storedPost = MutableStateFlow<FeedPostItem?>(null)
    private val _storedLookupDone = MutableStateFlow(false)

    private fun findPost(feed: List<FeedPostItem>): FeedPostItem? =
        feed.firstOrNull { it.id == postId || it.globalTransitId == postId || it.fileId == postId }
            ?: _storedPost.value

    private val _post: Flow<FeedPostItem?> =
        combine(timelineService.timeline, _storedPost) { feed, _ -> findPost(feed) }

    init {
        timelineService.start()
        viewModelScope.launch {
            if (findPost(timelineService.timeline.value) == null) {
                _storedPost.value = timelineService.findStoredPost(postId)
                    ?: timelineService.syncUntilStored(postId, 15.seconds, driveSyncManager::syncDrive)
            }
            _storedLookupDone.value = true
        }
        // Idempotent — hydrate contact/connection streams so author names resolve here too.
        contactService.start()
        // The sticker tray's StickerStream preload is dropped on session-restore launches (an
        // AuthConnectionCoordinator race); start() is idempotent, so calling it here keeps the tray working.
        stickerStream.start()
        viewModelScope.launch {
            _post.filterNotNull().collect { authorNames.resolveAuthorsOf(listOf(it)) }
        }
        // Reload whenever a sync batch bumps the header's reaction preview or replaces the file.
        viewModelScope.launch {
            _post.filterNotNull()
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
                .collect { post ->
                    // Nobody reacted ⇒ neither did we; never pay for a roster read on a bare post.
                    if (post.reactionPreview?.reactions.isNullOrEmpty()) {
                        _ownReactions.value = emptyList()
                        return@collect
                    }
                    _ownReactions.value = runCatching { reactionService.ownReactions(post) }
                        .onFailure {
                            Logger.w(throwable = it, tag = TAG) {
                                "ownReactions read failed for post=$postId: ${it.message}"
                            }
                        }
                        .getOrNull()
                }
        }
        viewModelScope.launch {
            _post.filterNotNull()
                .distinctUntilChangedBy {
                    listOf(it.driveId, it.channelId, it.authorOdinId, it.reactAccess)
                }
                .collect { post -> _canReact.value = permissionService.canReact(post) }
        }
        viewModelScope.launch {
            val self = credentialsManager.getActiveCredentials()?.domain
            _selfOdinId.value = self
            // You aren't in your own ContactService contacts, so without this your own posts show a raw domain.
            if (self != null) {
                _selfName.value =
                    runCatching { contactInfo.displayName(self) }.getOrNull()
            }
        }
    }

    // Folded so the main combine stays on the typed 5-arg overload.
    private val _detailAux = combine(
        _selfOdinId,
        _reactors,
        contactService.contacts,
        combine(_selfName, authorNames.names, ::Pair),
        _postAux,
    ) { self, reactors, contacts, (selfName, resolved), (liveReactions, canReact, ownReactions) ->
        val names = FeedAuthorNames.withContactNames(resolved, contacts)
        if (self != null && !selfName.isNullOrBlank()) names[self] = selfName
        DetailAux(self, reactors, names.toMap(), liveReactions, canReact, ownReactions)
    }

    // Needs the resolved post, not just [postId]: routing a peer comment read wants author/channel/globalTransitId.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val _comments: Flow<List<PostCommentItem>?> = _post.filterNotNull()
        .distinctUntilChangedBy {
            listOf(it.id, it.senderOdinId, it.globalTransitId, it.channelId)
        }
        .flatMapLatest { post ->
            commentsService.commentsFor(post).onEach { it?.let { comments -> resolveCommentOwnReactions(post, comments) } }
        }
        .onEach { it?.let(authorNames::resolveCommentAuthors) }
        .onStart { emit(null) }
        .combine(_commentOwnReactions) { comments, own -> comments?.map { it.withOwnReactions(own[it.id]) } }

    val uiState: StateFlow<PostDetailUiState> = combine(
        _post.onEach { _timelineEmitted.value = true },
        _comments,
        _replyingTo,
        _detailAux,
        combine(_timelineEmitted, _storedLookupDone, Boolean::and),
    ) { postRaw, comments, replyingTo, aux, lookedUp ->
        // Live tallies are trustworthy on OUR OWN post only — see [_liveReactionSummary]. A feed
        // reference's header preview is kept accurate by the author's distribution, so it wins elsewhere.
        val useLiveReactions = postRaw != null && postRaw.isAuthoredBy(aux.self)
        val post = postRaw?.copy(
            reactionPreview = aux.liveReactions
                ?.takeIf { useLiveReactions && it.reactions.isNotEmpty() }
                ?: postRaw.reactionPreview,
            commentCount = comments?.size ?: postRaw.commentCount,
        )?.withOwnReactions(aux.ownReactions)
        PostDetailUiState(
            post = post,
            comments = comments.orEmpty(),
            isLoadingComments = comments == null,
            isLoading = !lookedUp && post == null,
            replyingTo = replyingTo,
            selfOdinId = aux.self,
            displayNames = aux.displayNames,
            reactorsSheet = aux.reactors.list,
            isReactorsLoading = aux.reactors.loading,
            reactorsCounts = aux.reactors.counts,
            reactorsPartial = aux.reactors.partial,
            canReact = aux.canReact,
            errorMessage = null,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        PostDetailUiState(),
    )


    fun postComment(text: String, attachment: AttachmentInput?) {
        val body = text.trim()
        if (body.isEmpty() && attachment == null) return
        val replyTo = _replyingTo.value?.id
        viewModelScope.launch {
            try {
                commentsService.postComment(
                    postId = findPost(timelineService.timeline.value)?.id ?: postId,
                    body = body,
                    attachment = attachment,
                    replyToCommentId = replyTo,
                )
                _replyingTo.value = null
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "postComment failed: ${e.message}" }
                _events.tryEmit(PostDetailEvent.ShowSnackbar(e.message))
            }
        }
    }

    fun startReply(comment: PostCommentItem) {
        _replyingTo.value = comment
    }

    fun cancelReply() {
        _replyingTo.value = null
    }

    fun editComment(comment: PostCommentItem, newBody: String) {
        val versionTag = comment.versionTag ?: run {
            Logger.w(tag = TAG) { "editComment: comment ${comment.id} has no versionTag" }
            _events.tryEmit(PostDetailEvent.ShowSnackbar(null))
            return
        }
        val body = newBody.trim()
        if (body.isEmpty()) return
        viewModelScope.launch {
            try {
                commentsService.updateComment(
                    commentUniqueId = comment.id,
                    versionTag = versionTag,
                    body = body,
                )
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "editComment failed: ${e.message}" }
                _events.tryEmit(PostDetailEvent.ShowSnackbar(e.message))
            }
        }
    }

    fun deleteComment(comment: PostCommentItem) {
        viewModelScope.launch {
            try {
                commentsService.removeComment(comment.id)
                if (_replyingTo.value?.id == comment.id) _replyingTo.value = null
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "deleteComment failed: ${e.message}" }
                _events.tryEmit(PostDetailEvent.ShowSnackbar(e.message))
            }
        }
    }


    // Local flip: the header tally only moves once the author redistributes, so nothing else would light this up.
    fun togglePostReaction(emoji: String) {
        val post = uiState.value.post ?: return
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

    private fun flipOwnReaction(emoji: String) = _ownReactions.updateAndGet { it.orEmpty().flipped(emoji) }

    fun toggleCommentReaction(comment: PostCommentItem, emoji: String) {
        val post = uiState.value.post ?: return
        val followed = reactionService.isFollowedPost(post)
        // Unresolved, a tap would flip from an empty list and always add; the cached preview may predate our reaction.
        val unresolved = followed && comment.id !in _commentOwnReactions.value
        // A repeat tap while that read is in flight is the user waiting, not a second toggle.
        if (unresolved && !commentTapReads.add(comment.id)) return
        viewModelScope.launch {
            if (unresolved) {
                readCommentOwnReactions(post, comment)
                commentTapReads -= comment.id
                if (comment.id !in _commentOwnReactions.value) {
                    _events.tryEmit(PostDetailEvent.ShowSnackbar(null))
                    return@launch
                }
            }
            val reacted = if (followed) flipCommentOwnReaction(comment, emoji) else emoji !in comment.ownReactions
            try {
                reactionService.toggleReaction(post, comment, emoji, reacted)
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "toggleCommentReaction failed: ${e.message}" }
                if (followed) flipCommentOwnReaction(comment, emoji)
                _events.tryEmit(PostDetailEvent.ShowSnackbar(null))
            }
        }
    }

    private fun flipCommentOwnReaction(comment: PostCommentItem, emoji: String): Boolean {
        val next = _commentOwnReactions.updateAndGet { own ->
            own + (comment.id to (own[comment.id] ?: comment.ownReactions).flipped(emoji))
        }
        return emoji in next.getValue(comment.id)
    }

    // Once per comment, like the post's own read: re-reading would race the outbox send and undo a tap.
    private fun resolveCommentOwnReactions(post: FeedPostItem, comments: List<PostCommentItem>) {
        if (!reactionService.isFollowedPost(post)) return
        // Capped like the timeline's resolver; a tap reads any comment left unresolved.
        val pending = comments.filter { !it.reactionPreview?.reactions.isNullOrEmpty() && it.id !in commentOwnRequested }
            .take((CommentOwnReadLimit - commentOwnRequested.size).coerceAtLeast(0))
        commentOwnRequested += pending.map { it.id }
        if (pending.isEmpty()) return
        viewModelScope.launch { for (comment in pending) readCommentOwnReactions(post, comment) }
    }

    private suspend fun readCommentOwnReactions(post: FeedPostItem, comment: PostCommentItem) {
        val own = runCatching { reactionService.ownReactions(post, comment) }
            .onFailure {
                Logger.w(throwable = it, tag = TAG) { "comment ownReactions read failed for ${comment.id}: ${it.message}" }
            }
            .getOrNull() ?: return
        _commentOwnReactions.update { if (comment.id in it) it else it + (comment.id to own) }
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
        // The roster only sees our own identity's rows on a followed post, so it is flagged partial.
        val opened = ReactorsState(
            list = emptyList(),
            loading = true,
            counts = post.reactionPreview.emojiCounts(),
            partial = !post.isAuthoredBy(_selfOdinId.value),
        )
        _reactors.value = opened
        viewModelScope.launch {
            try {
                val reactors = reactionService.listReactors(post, null).map {
                    ReactionDisplayItem(
                        odinId = it.odinId.domainName,
                        displayName = contactService.resolveByOdinId(it.odinId).name
                            .ifBlank { it.odinId.domainName },
                        emoji = it.emoji,
                    )
                }
                // Drop if the user dismissed the sheet while the fetch was in flight.
                if (_reactors.value.list != null) {
                    _reactors.value = opened.copy(list = reactors, loading = false)
                }
            } catch (e: Exception) {
                Logger.e(throwable = e, tag = TAG) { "showReactors failed: ${e.message}" }
                _reactors.value = ReactorsState()
                _events.tryEmit(PostDetailEvent.ShowSnackbar(e.message))
            }
        }
    }

    fun dismissReactors() {
        _reactors.value = ReactorsState()
    }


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

private fun List<String>.flipped(emoji: String) = if (emoji in this) this - emoji else this + emoji

// [list] null == closed, non-null (possibly empty) == open.
private data class ReactorsState(
    val list: List<ReactionDisplayItem>? = null,
    val loading: Boolean = false,
    /** Authoritative per-emoji tallies off the post header; the roster can't be trusted for these. */
    val counts: Map<String, Int> = emptyMap(),
    val partial: Boolean = false,
)

private data class DetailAux(
    val self: OdinId?,
    val reactors: ReactorsState,
    val displayNames: Map<OdinId, String>,
    val liveReactions: ReactionSummary?,
    val canReact: CanReact?,
    val ownReactions: List<String>?,
)

sealed interface PostDetailEvent {
    data object NavigateBack : PostDetailEvent
    data class ShowSnackbar(val message: String?) : PostDetailEvent
    data class NavigateToAuthor(val odinId: OdinId) : PostDetailEvent

    data class OpenReport(val url: String) : PostDetailEvent
    data object OpenReportFailed : PostDetailEvent
}
