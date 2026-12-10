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
import id.homebase.chat.moments.shownInChatAt
import id.homebase.chat.moments.viewerRemoval
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.widget.EmojiReaction
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlin.uuid.Uuid

/** What the viewer shows and offers for a moment of a chat. */
data class MomentInChat(
    val conversationId: Uuid,
    /** Who made it a moment; null is me. */
    val sharedBy: OdinId?,
    /** For a mark, who posted the photos in the chat; null is me. */
    val sentBy: OdinId?,
    val isMarked: Boolean,
    /** The message "Show in chat" jumps to: the marked one, or a shared moment's status line. */
    val shownInChatAt: Uuid,
    /** Hide for me when false, else Remove for everyone. */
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
    override val offers = MomentsSourceOffers(audienceTools = false, newComments = false)

    private val moments = MutableStateFlow<Map<Uuid, ChatMoment>?>(null)
    private val comments = mutableMapOf<Uuid, StateFlow<List<MomentCommentItem>>>()

    override val feed: StateFlow<List<MomentFeedItem>> = flow {
        val self = credentialsManager.getActiveDomain()
        emitAll(
            momentStream.momentsFlow(conversationId, self).map { stream ->
                moments.value = stream.associateBy { it.momentMessageId }
                stream.map { it.toFeedItem(self) }
            },
        )
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    override val isLoaded: StateFlow<Boolean> =
        moments.map { it != null }.stateIn(scope, SharingStarted.Eagerly, false)

    override val pendingLocalPreviews: StateFlow<ImmutableMap<Uuid, Any>> =
        MutableStateFlow(persistentMapOf<Uuid, Any>()).asStateFlow()

    override fun commentsFor(momentId: Uuid): StateFlow<List<MomentCommentItem>> = comments.getOrPut(momentId) {
        moments.map { it?.get(momentId)?.source }
            .filterNotNull()
            .distinctUntilChangedBy { it.id }
            .flatMapLatest { source -> momentStream.repliesFlow(source) }
            .map { replies -> replies.map { it.toComment(momentId) } }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())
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
        sender.describeMoment(moment(moment.id).momentMessageId, description, momentStream)

    override suspend fun deleteMoment(momentId: Uuid, deleteForEveryone: Boolean) =
        sender.removeFromViewer(moment(momentId), momentStream, actions, credentialsManager.getActiveDomain())

    override suspend fun discardFailedMoment(momentId: Uuid) = Unit

    override suspend fun markViewed(upTo: MomentFeedItem) = Unit

    private fun moment(id: Uuid): ChatMoment =
        moments.value?.get(id) ?: throw IllegalArgumentException("No moment $id in this chat")

    private fun readOnly(): Nothing = throw UnsupportedOperationException("A chat's comments are its replies, written in the chat")

    private fun MessageUiModel.toComment(momentId: Uuid) = chatComment(momentId, chatTargetDrive.alias)

    private fun ChatMoment.toFeedItem(self: OdinId?) = chatMomentFeedItem(self, chatTargetDrive.alias)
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
        source = null,
        recipients = emptyList(),
        commentsEnabled = true,
        versionTag = message.versionTag,
        ownReactions = source.ownReactions,
        inChat = MomentInChat(
            conversationId = message.conversationId,
            sharedBy = message.postedBy(self).takeUnless { it == self },
            sentBy = photosBy.takeUnless { it == self }.takeIf { isMarked },
            isMarked = isMarked,
            shownInChatAt = shownInChatAt,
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
