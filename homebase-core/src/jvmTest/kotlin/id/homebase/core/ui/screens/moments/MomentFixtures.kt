package id.homebase.core.ui.screens.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.core.moments.services.MomentCommentItem
import id.homebase.core.moments.services.MomentFeedItem
import id.homebase.core.moments.services.MomentsLoad
import id.homebase.core.moments.services.MomentsSource
import id.homebase.core.moments.services.MomentsSourceOffers
import id.homebase.core.moments.services.view
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
    isEncrypted = false,
    payloads = payloads,
    description = description,
    userDateMs = atMs,
    createdMs = atMs,
    previewThumbnail = null,
    reactionPreview = null,
    senderOdinId = null,
    originalAuthor = OdinId("frodo.baggins.demo.rocks"),
    source = null,
    recipients = emptyList(),
    commentsEnabled = true,
    versionTag = null,
    ownReactions = emptyList(),
)

internal class FakeMomentsSource(
    moments: List<MomentFeedItem> = emptyList(),
    override val offers: MomentsSourceOffers = MomentsSourceOffers(),
) : MomentsSource {
    override val load = MutableStateFlow(MomentsLoad(moments, MomentsLoad.State.Loaded))
    override val feed = load.view { it.moments }
    override val pendingLocalPreviews: StateFlow<ImmutableMap<Uuid, Any>> = MutableStateFlow(persistentMapOf())
    override fun commentsFor(momentId: Uuid): StateFlow<List<MomentCommentItem>> = MutableStateFlow(emptyList())
    override suspend fun getReactionsForMoment(momentId: Uuid) = emptyList<id.homebase.core.widget.EmojiReaction>()
    override suspend fun toggleReactionOnMoment(momentId: Uuid, emoji: String) = error("not used")
    override suspend fun toggleReactionOnComment(commentId: Uuid, emoji: String) = error("not used")
    override suspend fun postComment(momentId: Uuid, body: String) = Unit
    override suspend fun editComment(commentId: Uuid, versionTag: Uuid, body: String) = Unit
    override suspend fun editDescription(moment: MomentFeedItem, versionTag: Uuid, description: String) = Unit
    override suspend fun deleteMoment(momentId: Uuid, deleteForEveryone: Boolean) = Unit
    override suspend fun deleteComment(commentId: Uuid, deleteForEveryone: Boolean) = Unit
    override suspend fun discardFailedMoment(momentId: Uuid) = Unit
    override suspend fun markViewed(upTo: MomentFeedItem) = Unit
}
