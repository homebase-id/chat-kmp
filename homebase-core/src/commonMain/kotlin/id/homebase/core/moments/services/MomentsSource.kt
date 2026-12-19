package id.homebase.core.moments.services

import id.homebase.api.client.drives.files.reactions.ToggleReactionResult
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.core.config.momentsLabeledDrive
import id.homebase.core.moments.MomentsPreferences
import id.homebase.core.moments.MomentsViewMode
import id.homebase.core.widget.EmojiReaction
import id.homebase.resources.MR
import id.homebase.resources.moments_detail_menu_delete
import kotlinx.collections.immutable.ImmutableMap
import org.jetbrains.compose.resources.StringResource
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlin.uuid.Uuid

/**
 * Where the Moments viewer (feed, detail pager, comments, reactions) reads its moments from and
 * sends its actions to, so one set of screens can show the Moments tab or another collection of
 * moments. Adding recipients, transfer history and exporting a video still reach the moments
 * drive directly: a viewer fed by another source doesn't offer them.
 *
 * Contract every implementation keeps:
 * - [load] holds every moment the source currently has, in no particular order (screens sort by
 *   view mode); it re-emits on any change, including reaction counts on an item. It leaves
 *   [MomentsLoad.State.Loading] once the first full read has finished or failed, and does not go
 *   back to it while the source lives. [feed] is its moments.
 * - [commentsFor] returns a live list of one moment's comments, newest first.
 * - [pendingLocalPreviews] maps a moment still being prepared for upload to a local image model
 *   to show until its payloads land; a source with no uploads of its own keeps it empty.
 * - Reactions toggle: the current user's emoji is added, or removed if already there. The
 *   change, like every write here, shows in [feed] / [commentsFor] without a reload.
 * - Ids passed to any method are ids of items this source emitted; an unknown id fails or is a
 *   no-op, never touches another source's data.
 * - The source decides what each action posts and to whom; the viewer adds nothing of its own.
 */
interface MomentsSource {
    /** What the viewer offers for this source beyond reading and reacting. */
    val offers: MomentsSourceOffers get() = MomentsSourceOffers()

    val load: StateFlow<MomentsLoad>
    val feed: StateFlow<List<MomentFeedItem>>
    val pendingLocalPreviews: StateFlow<ImmutableMap<Uuid, Any>>

    fun commentsFor(momentId: Uuid): StateFlow<List<MomentCommentItem>>

    suspend fun getReactionsForMoment(momentId: Uuid): List<EmojiReaction>
    suspend fun toggleReactionOnMoment(momentId: Uuid, emoji: String): ToggleReactionResult
    suspend fun toggleReactionOnComment(commentId: Uuid, emoji: String): ToggleReactionResult

    suspend fun postComment(momentId: Uuid, body: String)
    suspend fun editComment(commentId: Uuid, versionTag: Uuid, body: String)
    suspend fun editDescription(moment: MomentFeedItem, versionTag: Uuid, description: String)

    suspend fun deleteMoment(momentId: Uuid, deleteForEveryone: Boolean)
    suspend fun deleteComment(commentId: Uuid, deleteForEveryone: Boolean)

    /** Drops a moment whose upload failed for good and never reached the server. */
    suspend fun discardFailedMoment(momentId: Uuid)

    /** Records that the user has seen received moments up to [upTo]; monotonic, best-effort. */
    suspend fun markViewed(upTo: MomentFeedItem)

    /** [moment]'s detail page is showing; a source that keeps per-moment seen state records it here. */
    suspend fun markShown(moment: MomentFeedItem) = Unit

    /** How the detail menu takes [moment] away ([deleteMoment]). */
    fun removal(moment: MomentFeedItem): MomentRemoval =
        MomentRemoval(label = MR.string.moments_detail_menu_delete, confirms = true, failure = null)

    /** Back to where [momentId] was shared, for a source that has such a place; else nothing. */
    fun showInChat(momentId: Uuid) = Unit

    /** Something the viewer should say that no screen's own event covers, e.g. a removal only partly done. */
    val notices: Flow<StringResource> get() = emptyFlow()
}

/** The moments and how far their reading got, in one value so the two can't disagree. */
data class MomentsLoad(val moments: List<MomentFeedItem>, val state: State) {
    enum class State { Loading, Loaded, Failed }

    companion object {
        val Loading = MomentsLoad(emptyList(), State.Loading)
    }
}

/** [this] read through [transform] at every value, with no scope of its own to lag behind; keep [transform] cheap. */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
fun <T, R> StateFlow<T>.view(transform: (T) -> R): StateFlow<R> = object : StateFlow<R> {
    override val value: R get() = transform(this@view.value)
    override val replayCache: List<R> get() = listOf(value)
    override suspend fun collect(collector: FlowCollector<R>): Nothing {
        this@view.map(transform).distinctUntilChanged().collect(collector)
        error("A StateFlow never completes")
    }
}

/** The menu entry's [label]; whether it asks "for me or for everyone" first; what a failure says (null: nothing). */
data class MomentRemoval(val label: StringResource, val confirms: Boolean, val failure: StringResource?)

/**
 * [audienceTools]: adding people to a moment and its delivery list, which reach the moments drive directly.
 * [newComments]: a comment composer; without it comments are read-only.
 * [create]: posting a new moment from the feed.
 * [uploads]: its own moments upload from here, so the feed tracks their progress.
 * [viewModes]: the Album and Reels views and the menu between them; without it the feed is the Timeline.
 */
data class MomentsSourceOffers(
    val audienceTools: Boolean = true,
    val newComments: Boolean = true,
    val create: Boolean = true,
    val uploads: Boolean = true,
    val viewModes: Boolean = true,
)

/** What the feed and its detail are ordered and shown by: the user's choice, or the Timeline where the source has no [MomentsSourceOffers.viewModes]. */
fun MomentsSource.viewMode(preferences: MomentsPreferences): StateFlow<MomentsViewMode> =
    if (offers.viewModes) preferences.viewMode else TimelineOnly

private val TimelineOnly: StateFlow<MomentsViewMode> = MutableStateFlow(MomentsViewMode.Timeline)

/** The Moments tab: every moment on the moments drive. */
class MomentsDriveSource(
    private val feedService: MomentsFeedService,
    private val commentsService: MomentCommentsService,
    private val actionService: MomentActionService,
    private val postSender: MomentsPostSenderService,
    private val optimisticWriter: OptimisticWriter,
) : MomentsSource {
    override val load: StateFlow<MomentsLoad> get() = feedService.load
    override val feed: StateFlow<List<MomentFeedItem>> get() = feedService.feed
    override val pendingLocalPreviews: StateFlow<ImmutableMap<Uuid, Any>> get() = postSender.pendingLocalPreviews

    override fun commentsFor(momentId: Uuid) = commentsService.commentsFor(momentId)

    override suspend fun getReactionsForMoment(momentId: Uuid) = actionService.getReactionsForMoment(momentId)
    override suspend fun toggleReactionOnMoment(momentId: Uuid, emoji: String) =
        actionService.toggleReactionOnMoment(momentId, emoji)
    override suspend fun toggleReactionOnComment(commentId: Uuid, emoji: String) =
        actionService.toggleReactionOnComment(commentId, emoji)

    override suspend fun postComment(momentId: Uuid, body: String) {
        postSender.postComment(momentId = momentId, attachments = emptyList(), body = body)
    }

    override suspend fun editComment(commentId: Uuid, versionTag: Uuid, body: String) {
        postSender.updateComment(commentUniqueId = commentId, versionTag = versionTag, body = body)
    }

    override suspend fun editDescription(moment: MomentFeedItem, versionTag: Uuid, description: String) {
        postSender.updateMoment(
            momentUniqueId = moment.id,
            versionTag = versionTag,
            description = description,
            recipients = moment.recipients,
        )
    }

    override suspend fun deleteMoment(momentId: Uuid, deleteForEveryone: Boolean) =
        actionService.deleteMoment(momentId, deleteForEveryone)
    override suspend fun deleteComment(commentId: Uuid, deleteForEveryone: Boolean) =
        actionService.deleteComment(commentId, deleteForEveryone)

    override suspend fun discardFailedMoment(momentId: Uuid) {
        optimisticWriter.removeOptimisticFile(momentsLabeledDrive.drive.alias, momentId)
    }

    override suspend fun markViewed(upTo: MomentFeedItem) = feedService.markViewed(upTo.createdMs)
}
