package id.homebase.core.moments.services

import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.files.reactions.ToggleReactionResult
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.ChatMoment
import id.homebase.chat.moments.MomentStream
import id.homebase.chat.moments.canBeUnseen
import id.homebase.chat.moments.describeMoment
import id.homebase.chat.moments.isMarked
import id.homebase.chat.moments.postedBy
import id.homebase.chat.moments.ViewerRemovalResult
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
import id.homebase.resources.chat_moment_others_marks_kept
import id.homebase.resources.chat_moment_remove
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.stateIn
import org.jetbrains.compose.resources.StringResource
import kotlin.time.Instant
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
 * there are no pending previews. Seen state is the chat's seen-up-to, by the server time of the moment opened.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatMomentsSource(
    private val conversationId: Uuid,
    private val momentStream: MomentStream,
    private val actions: ChatMessageActionService,
    private val sender: ChatMessageSenderService,
    private val credentialsManager: CredentialsManager,
    private val scope: CoroutineScope,
    private val markSeen: suspend (conversationId: Uuid, upTo: Instant) -> Unit,
) : MomentsSource {
    override val offers = MomentsSourceOffers(audienceTools = false, newComments = false, create = false, uploads = false)

    private class Read(val moments: Map<Uuid, ChatMoment>, val load: MomentsLoad)

    private val read: StateFlow<Read> = flow {
        val self = credentialsManager.getActiveDomain()
        emitAll(
            momentStream.momentsFlow(conversationId, self).map { stream ->
                if (stream == null) {
                    Read(emptyMap(), MomentsLoad(emptyList(), MomentsLoad.State.Failed))
                } else {
                    val feed = stream.map { it.chatMomentFeedItem(self, chatTargetDrive.alias) }
                    Read(stream.associateBy { it.momentMessageId }, MomentsLoad(feed, MomentsLoad.State.Loaded))
                }
            },
        )
    }.stateIn(scope, SharingStarted.Eagerly, Read(emptyMap(), MomentsLoad.Loading))

    override val load: StateFlow<MomentsLoad> = read.view { it.load }
    override val feed: StateFlow<List<MomentFeedItem>> = load.view { it.moments }
    private val moments: StateFlow<Map<Uuid, ChatMoment>> = read.view { it.moments }
    private val comments = mutableMapOf<Uuid, StateFlow<List<MomentCommentItem>>>()
    private val shownInChatAt = Channel<Uuid>(Channel.BUFFERED)
    private val noticesSent = Channel<StringResource>(Channel.BUFFERED)
    private val unshownNotices = MutableStateFlow(0)

    /** The message each [showInChat] asks for: the marked one, or a shared moment's status line. */
    val shownInChat: Flow<Uuid> = shownInChatAt.receiveAsFlow()

    override val pendingLocalPreviews: StateFlow<ImmutableMap<Uuid, Any>> =
        MutableStateFlow(persistentMapOf<Uuid, Any>()).asStateFlow()

    // One read of the conversation for every moment's replies, while any page shows comments.
    private val replies: StateFlow<Map<Uuid, List<MessageUiModel>>> = moments
        .map { stream -> stream.values.map { it.source }.distinctBy { it.id } }
        .filter { it.isNotEmpty() }
        .distinctUntilChangedBy { sources -> sources.mapTo(HashSet()) { it.id } }
        .flatMapLatest { sources -> momentStream.repliesFlow(conversationId, sources) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    override fun commentsFor(momentId: Uuid): StateFlow<List<MomentCommentItem>> = comments.getOrPut(momentId) {
        combine(moments, replies) { stream, byMessage ->
            val source = stream[momentId]?.source ?: return@combine emptyList()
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

    override suspend fun deleteMoment(momentId: Uuid, deleteForEveryone: Boolean) {
        val result = sender.removeFromViewer(moment(momentId), momentStream, actions, credentialsManager.getActiveDomain())
        if (result == ViewerRemovalResult.OthersMarksKept && noticesSent.trySend(MR.string.chat_moment_others_marks_kept).isSuccess) {
            unshownNotices.update { it + 1 }
        }
    }

    override suspend fun discardFailedMoment(momentId: Uuid) = Unit

    override suspend fun markViewed(upTo: MomentFeedItem) = Unit

    override suspend fun markShown(moment: MomentFeedItem) {
        val shown = moments.value[moment.id]?.takeIf { it.canBeUnseen(credentialsManager.getActiveDomain()) } ?: return
        markSeen(conversationId, shown.message.created)
    }

    override fun removal(moment: MomentFeedItem): MomentRemoval =
        if (moment.inChat?.removesForEveryone == true) {
            MomentRemoval(MR.string.chat_moment_remove, confirms = false, failure = MR.string.chat_error_moment_remove)
        } else {
            MomentRemoval(MR.string.chat_moment_hide, confirms = false, failure = MR.string.chat_error_moment_hide)
        }

    override fun showInChat(momentId: Uuid) {
        moments.value[momentId]?.let { shownInChatAt.trySend(it.source.id) }
    }

    override val notices: Flow<StringResource> = noticesSent.receiveAsFlow().onEach { unshownNotices.update { it - 1 } }

    /** A notice is waiting for the moments list, the only screen that shows them. */
    val hasNoticeWaiting: Boolean get() = unshownNotices.value > 0

    private fun moment(id: Uuid): ChatMoment =
        moments.value[id] ?: throw IllegalArgumentException("No moment $id in this chat")

    private fun readOnly(): Nothing = throw UnsupportedOperationException("A chat's comments are its replies, written in the chat")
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
