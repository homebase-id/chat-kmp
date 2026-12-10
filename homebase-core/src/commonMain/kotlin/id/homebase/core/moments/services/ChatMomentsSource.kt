package id.homebase.core.moments.services

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.files.reactions.ToggleReactionResult
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.ChatMoment
import id.homebase.chat.moments.MomentStream
import id.homebase.chat.moments.describeMoment
import id.homebase.chat.moments.isMarked
import id.homebase.chat.moments.postedBy
import id.homebase.chat.moments.removeFromViewer
import id.homebase.chat.moments.viewerRemoval
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.widget.EmojiReaction
import id.homebase.resources.MR
import id.homebase.resources.chat_error_moment_hide
import id.homebase.resources.chat_error_moment_remove
import id.homebase.resources.chat_moment_hide
import id.homebase.resources.chat_moment_remove
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlin.uuid.Uuid

/** What the viewer shows for a chat's moment beyond a drive moment's fields. */
data class MomentInChat(
    val isMarked: Boolean,
    /** For a mark, who posted the photos in the chat; null is me. */
    val sentBy: OdinId?,
    val removesForEveryone: Boolean,
)

/**
 * One chat's moments ([MomentStream.momentsFlow]: my stream), for the Moments viewer. A moment's reactions and
 * comments are the chat message's own: the shared moment's, or the marked message's. Comments are its replies
 * in the chat, read-only, since a new one would be a chat reply in the conversation. Nothing here uploads, so
 * there are no pending previews; seen state isn't kept yet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatMomentsSource(
    private val conversationId: Uuid,
    private val momentStream: MomentStream,
    private val actions: ChatMessageActionService,
    private val sender: ChatMessageSenderService,
    private val credentialsManager: CredentialsManager,
    private val scope: CoroutineScope,
) : MomentsSource {
    override val offers = MomentsSourceOffers(audienceTools = false, newComments = false, create = false)

    private class Loaded(val moments: Map<Uuid, ChatMoment>, val feed: List<MomentFeedItem>)

    // Null until the first read; feed and isLoaded are views of it, so they can't disagree.
    private val loaded: StateFlow<Loaded?> = flow {
        val self = credentialsManager.getActiveDomain()
        emitAll(
            momentStream.momentsFlow(conversationId, self).map { stream ->
                Loaded(stream.associateBy { it.momentMessageId }, stream.map { it.chatMomentFeedItem(self, chatTargetDrive.alias) })
            },
        )
    }.stateIn(scope, SharingStarted.Eagerly, null)

    private val moments: StateFlow<Map<Uuid, ChatMoment>?> = loaded.view { it?.moments }
    private val comments = mutableMapOf<Uuid, StateFlow<List<MomentCommentItem>>>()
    private val shownInChatAt = Channel<Uuid>(Channel.BUFFERED)

    /** The message each [showInChat] asks for: the marked one, or a shared moment's status line. */
    val shownInChat: Flow<Uuid> = shownInChatAt.receiveAsFlow()

    override val feed: StateFlow<List<MomentFeedItem>> = loaded.view { it?.feed.orEmpty() }

    override val isLoaded: StateFlow<Boolean> = loaded.view { it != null }

    override val pendingLocalPreviews: StateFlow<ImmutableMap<Uuid, Any>> =
        MutableStateFlow(persistentMapOf<Uuid, Any>()).asStateFlow()

    // One read of the conversation for every moment's replies, while any page shows comments.
    private val replies: StateFlow<Map<Uuid, List<MessageUiModel>>> = moments.filterNotNull()
        .map { stream -> stream.values.map { it.source }.distinctBy { it.id } }
        .distinctUntilChangedBy { sources -> sources.mapTo(HashSet()) { it.id } }
        .flatMapLatest { sources -> momentStream.repliesFlow(conversationId, sources) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    override fun commentsFor(momentId: Uuid): StateFlow<List<MomentCommentItem>> = comments.getOrPut(momentId) {
        combine(moments, replies) { stream, byMessage ->
            val source = stream?.get(momentId)?.source ?: return@combine emptyList()
            byMessage[source.id].orEmpty().map { it.chatComment(momentId, chatTargetDrive.alias) }
        }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())
    }

    override suspend fun getReactionsForMoment(momentId: Uuid): List<EmojiReaction> =
        actions.getReactions(moment(momentId).source.id)

    override suspend fun toggleReactionOnMoment(momentId: Uuid, emoji: String): ToggleReactionResult =
        actions.toggleReaction(conversationId, moment(momentId).source.id, emoji)

    override suspend fun toggleReactionOnComment(commentId: Uuid, emoji: String): ToggleReactionResult =
        actions.toggleReaction(conversationId, commentId, emoji)

    override suspend fun postComment(momentId: Uuid, body: String) = readOnly()
    override suspend fun editComment(commentId: Uuid, versionTag: Uuid, body: String) = readOnly()
    override suspend fun deleteComment(commentId: Uuid, deleteForEveryone: Boolean) = readOnly()

    override suspend fun editDescription(moment: MomentFeedItem, versionTag: Uuid, description: String) =
        sender.describeMoment(moment.id, description, momentStream)

    override suspend fun deleteMoment(momentId: Uuid, deleteForEveryone: Boolean) =
        sender.removeFromViewer(moment(momentId), momentStream, actions, credentialsManager.getActiveDomain())

    override suspend fun discardFailedMoment(momentId: Uuid) = Unit

    override suspend fun markViewed(upTo: MomentFeedItem) = Unit

    override fun removal(moment: MomentFeedItem): MomentRemoval =
        if (moment.inChat?.removesForEveryone == true) {
            MomentRemoval(MR.string.chat_moment_remove, confirms = false, failure = MR.string.chat_error_moment_remove)
        } else {
            MomentRemoval(MR.string.chat_moment_hide, confirms = false, failure = MR.string.chat_error_moment_hide)
        }

    override fun showInChat(momentId: Uuid) {
        moments.value?.get(momentId)?.let { shownInChatAt.trySend(it.source.id) }
    }

    private fun moment(id: Uuid): ChatMoment =
        moments.value?.get(id) ?: throw IllegalArgumentException("No moment $id in this chat")

    private fun readOnly(): Nothing = throw UnsupportedOperationException("A chat's comments are its replies, written in the chat")
}

/** [this] read through [transform] at every value, with no scope of its own to lag behind. */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
internal fun <T, R> StateFlow<T>.view(transform: (T) -> R): StateFlow<R> = object : StateFlow<R> {
    override val value: R get() = transform(this@view.value)
    override val replayCache: List<R> get() = listOf(value)
    override suspend fun collect(collector: FlowCollector<R>): Nothing {
        this@view.map(transform).distinctUntilChanged().collect(collector)
        error("A StateFlow never completes")
    }
}

internal fun ChatMoment.chatMomentFeedItem(self: OdinId?, chatDriveId: Uuid): MomentFeedItem {
    val photosBy = source.postedBy(self)
    return MomentFeedItem(
        id = momentMessageId,
        fileId = source.fileId,
        driveId = chatDriveId,
        keyHeader = source.keyHeader,
        isEncrypted = true,
        payloads = payloads,
        description = description.orEmpty(),
        userDateMs = source.userDate.toEpochMilliseconds(),
        createdMs = sharedAt.toEpochMilliseconds(),
        previewThumbnail = source.previewThumbnail,
        reactionPreview = source.reactionPreview,
        senderOdinId = message.postedBy(self).takeUnless { it == self },
        originalAuthor = photosBy,
        source = MomentSource.Conversation(message.conversationId),
        recipients = emptyList(),
        commentsEnabled = true,
        versionTag = message.versionTag,
        ownReactions = source.ownReactions,
        inChat = MomentInChat(
            isMarked = isMarked,
            sentBy = photosBy.takeUnless { it == self }.takeIf { isMarked },
            removesForEveryone = viewerRemoval(self).forEveryone,
        ),
    )
}

internal fun MessageUiModel.chatComment(momentId: Uuid, chatDriveId: Uuid) = MomentCommentItem(
    id = id,
    momentId = momentId,
    senderOdinId = sender,
    displayName = displayName,
    body = content,
    userDateMs = userDate.toEpochMilliseconds(),
    fileId = fileId,
    driveId = chatDriveId,
    keyHeader = keyHeader,
    payloads = payloads.orEmpty(),
    previewThumbnail = previewThumbnail,
    // Null hides edit and delete: those stay in the chat.
    versionTag = null,
    reactionPreview = reactionPreview,
)
