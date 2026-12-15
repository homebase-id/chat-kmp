package id.homebase.core.moments.services

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.files.reactions.ToggleReactionResult
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.common.OdinId
import id.homebase.core.widget.EmojiReaction
import id.homebase.resources.MR
import id.homebase.resources.moments_detail_menu_delete
import org.jetbrains.compose.resources.StringResource
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlin.uuid.Uuid

/**
 * Where the Moments viewer (feed, detail pager, comments, reactions) reads its moments from and
 * sends its actions to.
 *
 * Contract every implementation keeps:
 * - [load] holds every moment the source currently has, in no particular order (screens sort by
 *   view mode); it re-emits on any change, including reaction counts on an item. It leaves
 *   [MomentsLoad.State.Loading] once the first full read has finished or failed, and does not go
 *   back to it while the source lives. [feed] is its moments.
 * - [commentsFor] returns a live list of one moment's comments, newest first.
 * - Reactions toggle: the current user's emoji is added, or removed if already there. The
 *   change, like every write here, shows in [feed] / [commentsFor] without a reload.
 * - Ids passed to any method are ids of items this source emitted; an unknown id fails or is a
 *   no-op, never touches another source's data.
 * - The source decides what each action posts and to whom; the viewer adds nothing of its own.
 */
interface MomentsSource {
    val load: StateFlow<MomentsLoad>
    val feed: StateFlow<List<MomentFeedItem>>

    fun commentsFor(momentId: Uuid): StateFlow<List<MomentCommentItem>>

    suspend fun getReactionsForMoment(momentId: Uuid): List<EmojiReaction>
    suspend fun toggleReactionOnMoment(momentId: Uuid, emoji: String): ToggleReactionResult
    suspend fun toggleReactionOnComment(commentId: Uuid, emoji: String): ToggleReactionResult

    suspend fun editComment(commentId: Uuid, versionTag: Uuid, body: String)
    suspend fun editDescription(moment: MomentFeedItem, versionTag: Uuid, description: String)

    suspend fun deleteMoment(momentId: Uuid, deleteForEveryone: Boolean)
    suspend fun deleteComment(commentId: Uuid, deleteForEveryone: Boolean)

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
 * Everything the feed list and detail screens need from a single moment. Drive-level fields stay
 * raw so the media widgets can render encrypted payloads directly.
 */
data class MomentFeedItem(
    val id: Uuid,
    val fileId: Uuid,
    val driveId: Uuid,
    val keyHeader: KeyHeader,
    /** Whether the server stores the file encrypted: its payloads then need [keyHeader] and their own IVs. */
    val isEncrypted: Boolean,
    val payloads: List<PayloadDescriptor>,
    val description: String,
    /** Falls back to the capture time; drives the Album sort, where [createdMs] (when it was shared) drives Timeline. */
    val userDateMs: Long,
    val createdMs: Long,
    val previewThumbnail: EmbeddedThumb?,
    val reactionPreview: ReactionSummary?,
    /** Who shared it; null when it is mine. */
    val senderOdinId: OdinId?,
    /** Whose photos they are, set on my own moments too: the feed avatar. */
    val originalAuthor: OdinId?,
    val source: MomentSource?,
    val recipients: List<OdinId>,
    /** False hides the whole comments section. */
    val commentsEnabled: Boolean,
    /** Needed to edit the description; null while the write is still local. */
    val versionTag: Uuid?,
    /** Emojis I have reacted with, so a tap can show adding or taking away. */
    val ownReactions: List<String>,
    val inChat: MomentInChat? = null,
)

sealed interface MomentSource {
    data class Conversation(val conversationId: Uuid) : MomentSource
}

/** Everything a comment list/item needs from a single comment. */
data class MomentCommentItem(
    val id: Uuid,
    val momentId: Uuid,
    val senderOdinId: OdinId?,
    val displayName: String,
    val body: String,
    val userDateMs: Long,
    val fileId: Uuid,
    val driveId: Uuid,
    val keyHeader: KeyHeader,
    val payloads: List<PayloadDescriptor>,
    val previewThumbnail: EmbeddedThumb?,
    /** Null hides edit and delete. */
    val versionTag: Uuid?,
    val reactionPreview: ReactionSummary?,
)
