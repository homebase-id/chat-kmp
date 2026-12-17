package id.homebase.core.ui.screens.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.core.moments.services.MomentCommentItem
import id.homebase.core.moments.services.MomentFeedItem
import id.homebase.core.moments.services.MomentInChat
import id.homebase.core.moments.services.MomentRemoval
import id.homebase.core.moments.services.MomentsLoad
import id.homebase.core.moments.services.MomentsSource
import id.homebase.core.moments.services.view
import id.homebase.resources.MR
import id.homebase.resources.chat_moment_hide
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.StringResource
import kotlin.uuid.Uuid

internal fun testMoment(
    payloads: List<PayloadDescriptor> = emptyList(),
    description: String = "A note",
    atMs: Long = 1_790_000_000_000L,
) = MomentFeedItem(
    id = Uuid.random(),
    fileId = Uuid.random(),
    driveId = Uuid.random(),
    keyHeader = KeyHeader.empty(),
    payloads = payloads,
    description = description,
    userDateMs = atMs,
    createdMs = atMs,
    previewThumbnail = null,
    reactionPreview = null,
    senderOdinId = null,
    originalAuthor = OdinId("frodo.baggins.demo.rocks"),
    versionTag = null,
    ownReactions = emptyList(),
    inChat = MomentInChat(isMarked = false, sentBy = null, removesForEveryone = false),
)

internal class FakeMomentsSource(moments: List<MomentFeedItem> = emptyList()) : MomentsSource {
    override val load = MutableStateFlow(MomentsLoad(moments, MomentsLoad.State.Loaded))
    override val feed = load.view { it.moments }
    override fun commentsFor(momentId: Uuid): StateFlow<List<MomentCommentItem>> = MutableStateFlow(emptyList())
    override suspend fun getReactionsForMoment(momentId: Uuid) = emptyList<id.homebase.core.widget.EmojiReaction>()
    override suspend fun toggleReactionOnMoment(momentId: Uuid, emoji: String) = error("not used")
    override suspend fun toggleReactionOnComment(commentId: Uuid, emoji: String) = error("not used")
    override suspend fun editDescription(moment: MomentFeedItem, versionTag: Uuid, description: String) = Unit
    override suspend fun deleteMoment(momentId: Uuid) = Unit
    override suspend fun markShown(moment: MomentFeedItem) = Unit
    override fun removal(moment: MomentFeedItem) = MomentRemoval(MR.string.chat_moment_hide, failure = null)
    override fun showInChat(momentId: Uuid) = Unit
    override val notices: Flow<StringResource> = emptyFlow()
}
