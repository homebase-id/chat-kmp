package id.homebase.core.moments.services

import id.homebase.api.client.drives.files.reactions.ToggleReactionResult
import id.homebase.core.widget.EmojiReaction
import kotlinx.coroutines.flow.StateFlow
import kotlin.uuid.Uuid

/**
 * Where the Moments viewer (feed, detail pager, comments, reactions) reads its moments from and
 * sends its actions to. The viewer renders whatever this source holds and never reaches past it
 * to a drive, so one set of screens can show the Moments tab or another collection of moments.
 *
 * Contract every implementation keeps:
 * - [feed] holds every moment the source currently has, in no particular order (screens sort by
 *   view mode); it re-emits a new list on any change, including reaction counts on an item.
 * - [isLoaded] turns true once the first full read of [feed] has finished, even if it is empty,
 *   and does not turn false again while the source lives.
 * - [commentsFor] returns a live list of one moment's comments, newest first.
 * - Reactions toggle: the current user's [emoji] is added, or removed if already there. The
 *   change shows in [feed] / [commentsFor] without a reload.
 * - Ids passed to any method are ids of items this source emitted; an unknown id fails or is a
 *   no-op, never touches another source's data.
 * - The source decides what each action posts and to whom; the viewer adds nothing of its own.
 */
interface MomentsSource {
    val feed: StateFlow<List<MomentFeedItem>>
    val isLoaded: StateFlow<Boolean>
    val capabilities: MomentsCapabilities

    fun commentsFor(momentId: Uuid): StateFlow<List<MomentCommentItem>>

    suspend fun getReactionsForMoment(momentId: Uuid): List<EmojiReaction>
    suspend fun toggleReactionOnMoment(momentId: Uuid, emoji: String): ToggleReactionResult
    suspend fun toggleReactionOnComment(commentId: Uuid, emoji: String): ToggleReactionResult

    suspend fun deleteMoment(momentId: Uuid, deleteForEveryone: Boolean)
    suspend fun deleteComment(commentId: Uuid, deleteForEveryone: Boolean)

    /** Records that the user has seen received moments up to [newestReceivedCreatedMs]; monotonic, best-effort. */
    suspend fun markViewed(newestReceivedCreatedMs: Long)
}

/** What the viewer offers on top of reading and reacting; the Moments tab offers all of it. */
data class MomentsCapabilities(
    val canCreate: Boolean,
    val canEditAudience: Boolean,
    val showsProfileHeader: Boolean,
)

/** The Moments tab: every moment on the moments drive, through today's services. */
class MomentsDriveSource(
    private val feedService: MomentsFeedService,
    private val commentsService: MomentCommentsService,
    private val actionService: MomentActionService,
) : MomentsSource {
    override val feed: StateFlow<List<MomentFeedItem>> get() = feedService.feed
    override val isLoaded: StateFlow<Boolean> get() = feedService.isLoaded
    override val capabilities = MomentsCapabilities(canCreate = true, canEditAudience = true, showsProfileHeader = true)

    override fun commentsFor(momentId: Uuid) = commentsService.commentsFor(momentId)

    override suspend fun getReactionsForMoment(momentId: Uuid) = actionService.getReactionsForMoment(momentId)
    override suspend fun toggleReactionOnMoment(momentId: Uuid, emoji: String) =
        actionService.toggleReactionOnMoment(momentId, emoji)
    override suspend fun toggleReactionOnComment(commentId: Uuid, emoji: String) =
        actionService.toggleReactionOnComment(commentId, emoji)

    override suspend fun deleteMoment(momentId: Uuid, deleteForEveryone: Boolean) =
        actionService.deleteMoment(momentId, deleteForEveryone)
    override suspend fun deleteComment(commentId: Uuid, deleteForEveryone: Boolean) =
        actionService.deleteComment(commentId, deleteForEveryone)

    override suspend fun markViewed(newestReceivedCreatedMs: Long) = feedService.markViewed(newestReceivedCreatedMs)
}
