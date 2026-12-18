package id.homebase.chat.moments

import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import co.touchlab.kermit.Logger
import id.homebase.chat.services.ChatMessageStream
import id.homebase.chat.services.ChatMessagesData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformLatest
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.convo.ConversationParticipantLookup
import id.homebase.chat.widget.replyQuoteConversationMediaPayloads
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** What the open chat knows of its moments: the facts its menus decide on, and what its Moments button shows (null: no moments). */
data class MomentsInChat(
    val moments: ConversationMoments,
    val unseen: UnseenMoments?,
    val thumbnails: Map<Uuid, MomentThumbnail>,
)

/** The image a moment's status line shows: the first item the stream resolved it to, on the message holding it. */
data class MomentThumbnail(val source: MessageUiModel, val payload: PayloadDescriptor)

private const val MaxMomentLineThumbnails = 3

/**
 * By moment message id, each moment resolved alone ([resolveMoment]): a retracted one, one whose target is gone or
 * one I hid has none, while one the stream drops as a repeat of a photo an earlier moment holds keeps its own.
 */
internal fun momentThumbnails(
    moments: List<MessageUiModel>,
    targets: Map<Uuid, MessageUiModel>,
    retracted: Retracted,
): Map<Uuid, MomentThumbnail> = moments.mapNotNull { message ->
    val moment = resolveMoment(message, targets, retracted, leaveOutHidden = true) ?: return@mapNotNull null
    moment.payloads.firstOrNull()?.let { message.id to MomentThumbnail(moment.source, it) }
}.toMap()

/** The chat's moment line and the moment it opens grow one from the other under this key. */
fun momentHeroKey(momentMessageId: Uuid): String = "moment-hero-$momentMessageId"

/** A status line's images for its [messageIds] (oldest first), newest first. */
fun momentLineThumbnails(messageIds: List<Uuid>, thumbnails: Map<Uuid, MomentThumbnail>): List<MomentThumbnail> =
    messageIds.asReversed().mapNotNull(thumbnails::get).take(MaxMomentLineThumbnails)

/** One moment in a conversation's stream, resolved to the media it shows. */
data class ChatMoment(
    val message: MessageUiModel,
    val description: String?,
    /** The message holding the media: the moment itself, or the message it marks. */
    val source: MessageUiModel,
    val payloads: List<PayloadDescriptor>,
    val sourceHashes: Map<String, Uuid>,
) {
    val momentMessageId: Uuid get() = message.id
    val sharedBy: OdinId? get() = message.originalAuthor
    val sharedAt: Instant get() = message.userDate
}

/** Every moment in a conversation, read from the local database. */
@OptIn(ExperimentalCoroutinesApi::class)
class MomentStream(
    private val chatMessageStream: ChatMessageStream,
    private val conversations: ConversationParticipantLookup,
) {

    /**
     * My stream, newest first: only sent moments, and what I hid is left out; see [resolveMoments]. My retractions
     * still sending already count, as in [conversationMoments].
     */
    suspend fun momentsIn(conversationId: Uuid, self: OdinId? = null): List<ChatMoment> {
        val (all, targets) = load(conversationId)
        return myStream(all, targets, self)
    }

    /**
     * The chat-wide facts and the unseen moments, from one read per change. Reread when the chat database changes for the
     * conversation (a batch for it, a finished sync, an upload ending) and when a moment in its loaded window
     * changes; a failed read is logged and skipped. The unseen count follows the chat's seen-up-to without a reread.
     */
    fun conversationMomentsFlow(conversationId: Uuid, self: OdinId?): Flow<MomentsInChat> {
        val reads = reread(conversationId, momentChanges(conversationId)) {
            val (all, targets) = load(conversationId)
            val retracted = myRetractions(all, targets, self)
            val sent = all.filter { it.isOnServer }
            Triple(
                conversationMoments(conversationId, all, targets, self),
                resolveMoments(sent, targets, retracted, leaveOutHidden = true),
                momentThumbnails(sent, targets, retracted),
            )
        }
        return combine(reads, conversations.momentsSeenUpToFlow(conversationId)) { (moments, mine, thumbnails), seenUpTo ->
            MomentsInChat(moments, unseenMoments(mine, seenUpTo, self), thumbnails)
        }
    }

    private fun myStream(all: List<MessageUiModel>, targets: Map<Uuid, MessageUiModel>, self: OdinId?): List<ChatMoment> =
        resolveMoments(all.filter { it.isOnServer }, targets, myRetractions(all, targets, self), leaveOutHidden = true)

    private fun myRetractions(all: List<MessageUiModel>, targets: Map<Uuid, MessageUiModel>, self: OdinId?): Retracted {
        val byId = all.associateBy { it.id }
        return honouredRetractions(all, { byId[it] ?: targets[it] }, self, countMyUnsent = true)
    }

    /**
     * [momentsIn], reread as [conversationMomentsFlow] is (my own optimistic writes, a reaction or a hide, arrive as
     * a batch for the conversation), and read at once: the chat may not have loaded a window. A first read that
     * fails gives null, so the viewer isn't left loading; the next change reads again.
     */
    fun momentsFlow(conversationId: Uuid, self: OdinId?): Flow<List<ChatMoment>?> =
        reread(conversationId, momentChanges(conversationId), readAtOnce = true, onFirstFailure = { null }) {
            momentsIn(conversationId, self)
        }

    /** [repliesTo], read at once and reread only on a change in this conversation: a batch for it, or a reply in its window. */
    fun repliesFlow(conversationId: Uuid, messages: List<MessageUiModel>): Flow<Map<Uuid, List<MessageUiModel>>> {
        val changes = merge(
            chatMessageStream.conversationBatches(conversationId),
            windowChanges(conversationId) { window ->
                window.filter { it.messageAppData.replyPreview != null }.map { Triple(it.id, it.isDeleted, it.versionTag) }
            },
        )
        return reread(conversationId, changes, readAtOnce = true) { repliesTo(conversationId, messages) }
    }

    /**
     * The replies in the chat quoting each of [messages], by the id they quote, newest first: one read of the
     * conversation, newest first, back to the oldest of them, since replies come after what they quote.
     */
    suspend fun repliesTo(conversationId: Uuid, messages: List<MessageUiModel>): Map<Uuid, List<MessageUiModel>> {
        val oldest = messages.minOfOrNull { it.userDate } ?: return emptyMap()
        val ids = messages.mapTo(HashSet()) { it.id }
        val exitedAt = conversations.getConversationById(conversationId)?.exitedAt
        val read = mutableListOf<MessageUiModel>()
        var cursor: QueryBatchCursor? = null
        do {
            val page = chatMessageStream.fetchMessages(conversationId = conversationId, cursor = cursor)
            read += page.records
            cursor = page.cursor
        } while (page.hasMoreRows && page.records.lastOrNull()?.let { it.userDate >= oldest } == true)
        return repliesIn(read, ids, exitedAt)
    }

    private fun momentChanges(conversationId: Uuid): Flow<Unit> = merge(
        windowChanges(conversationId) { window ->
            window.filter { it.dataType == ChatProtocol.ChatMomentMessageDataType }
                .map { WindowMoment(it.id, it.isDeleted, it.isPendingSend, it.isFailedSend, it.isMomentHidden, it.momentDescriptor()) }
        },
        chatMessageStream.databaseChanges(conversationId),
    )

    private fun windowChanges(conversationId: Uuid, key: (List<MessageUiModel>) -> Any): Flow<Unit> =
        chatMessageStream.observeMessages(conversationId)
            .filterIsInstance<ChatMessagesData.Messages>()
            .map { key(it.window.messages) }
            .distinctUntilChanged()
            .map { }

    private fun <T> reread(
        conversationId: Uuid,
        changes: Flow<Unit>,
        readAtOnce: Boolean = false,
        onFirstFailure: (() -> T)? = null,
        read: suspend () -> T,
    ): Flow<T> = flow {
        var hasRead = false
        val start = if (readAtOnce) flowOf(Unit) else emptyFlow()
        emitAll(
            merge(start, changes).transformLatest {
                try {
                    emit(read())
                    hasRead = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(tag = "MomentStream", throwable = e) { "Couldn't read the moments of $conversationId" }
                    if (!hasRead && onFirstFailure != null) {
                        hasRead = true
                        emit(onFirstFailure())
                    }
                }
            },
        )
    }

    suspend fun message(id: Uuid): MessageUiModel? = chatMessageStream.getMessage(id)

    suspend fun conversationMoments(conversationId: Uuid, self: OdinId?): ConversationMoments {
        val (moments, targets) = load(conversationId)
        return conversationMoments(conversationId, moments, targets, self)
    }

    private suspend fun load(conversationId: Uuid): Pair<List<MessageUiModel>, Map<Uuid, MessageUiModel>> {
        val moments = mutableListOf<MessageUiModel>()
        var cursor: QueryBatchCursor? = null
        do {
            val page = chatMessageStream.fetchMessages(
                conversationId = conversationId,
                cursor = cursor,
                datatypesAnyOf = listOf(ChatProtocol.ChatMomentMessageDataType),
            )
            moments += page.records
            cursor = page.cursor
        } while (page.hasMoreRows)

        val targetIds = moments.mapNotNull { it.momentDescriptor()?.target }.distinct()
        val targets = targetIds.chunked(TARGET_CHUNK)
            .flatMap { chatMessageStream.getMessages(it, conversationId).records }
            .associateBy { it.id }
        val exitedAt = conversations.getConversationById(conversationId)?.exitedAt
        return moments.filterNot { it.isHiddenByExit(exitedAt) } to targets.filterValues { !it.isHiddenByExit(exitedAt) }
    }

    private data class WindowMoment(
        val id: Uuid,
        val isDeleted: Boolean,
        val isPendingSend: Boolean,
        val isFailedSend: Boolean,
        val isHidden: Boolean,
        val descriptor: MomentDescriptor?,
    )

    private companion object {
        const val TARGET_CHUNK = 500
    }
}

/**
 * [moments] resolved against [targets] (marked messages by id), newest first by the server's
 * [MessageUiModel.created], which the sender can't set. A moment that's deleted, doesn't parse, is retracted, or
 * marks a message that's missing, deleted or without the chosen media is left out, and so is what an honoured
 * retraction ([honouredRetractions]) takes and, with [leaveOutHidden], what I hid. A source hash appears once (a
 * payload without one, once per message): a later moment loses what an earlier one holds, and goes if nothing
 * remains. The source's own hashes win over a marker's copies, so nobody can re-hash another's photo.
 */
internal fun resolveMoments(
    moments: List<MessageUiModel>,
    targets: Map<Uuid, MessageUiModel>,
    retracted: Retracted = emptyMap(),
    leaveOutHidden: Boolean = false,
): List<ChatMoment> {
    val candidates = moments.sortedBy { it.created }.mapNotNull { resolveMoment(it, targets, retracted, leaveOutHidden) }
    val sharedIds = candidates.filter { it.source.id == it.momentMessageId }.map { it.momentMessageId }.toSet()
    // A mark of a moment message comes after it, whatever the servers' times: the share keeps its photos.
    val kept = candidates.flatMap { moment -> moment.payloads.map { moment to it } }
        .sortedBy { (moment, _) -> moment.source.id != moment.momentMessageId && moment.source.id in sharedIds }
        .distinctBy { (moment, payload) -> momentMediaKey(moment.sourceHashes[payload.key], moment.source.id, payload.key) }
        .groupBy({ it.first.momentMessageId }, { it.second })
    return candidates.mapNotNull { moment ->
        val payloads = kept[moment.momentMessageId] ?: return@mapNotNull null
        moment.copy(
            payloads = payloads,
            sourceHashes = payloads.mapNotNull { p -> moment.sourceHashes[p.key]?.let { p.key to it } }.toMap(),
        )
    }.reversed()
}

/** [moment] resolved on its own, before [resolveMoments] drops repeats; null when it shows nothing. */
internal fun resolveMoment(
    moment: MessageUiModel,
    targets: Map<Uuid, MessageUiModel>,
    retracted: Retracted,
    leaveOutHidden: Boolean,
): ChatMoment? {
    if (moment.isDeleted || (leaveOutHidden && moment.isMomentHidden)) return null
    val descriptor = moment.momentDescriptor() ?: return null
    if (descriptor.isRetraction || descriptor.isRetractedShare) return null
    val source = if (descriptor.target == null) moment else targets[descriptor.target]?.takeUnless { it.isDeleted } ?: return null
    return ChatMoment(
        message = moment,
        description = descriptor.description,
        source = source,
        payloads = source.momentMedia().filter { descriptor.keys.covers(it.key) && !retracted.takes(moment.id, it.key) },
        sourceHashes = descriptor.sourceHashes + source.sourceHashes(),
    )
}

/** Each retracted moment's id to the payload keys it loses, null for all. */
internal typealias Retracted = Map<Uuid, Set<String>?>

internal fun retractionsIn(moments: List<MessageUiModel>, targets: Map<Uuid, MessageUiModel>, self: OdinId?): Retracted {
    val byId = moments.associateBy { it.id }
    return honouredRetractions(moments, { byId[it] ?: targets[it] }, self)
}

/**
 * A retraction counts only from whoever posted the photos the moment shows in this chat; [find] looks up moments and
 * targets. With [countMyUnsent], my retractions still sending count too.
 */
internal fun honouredRetractions(
    messages: List<MessageUiModel>,
    find: (Uuid) -> MessageUiModel?,
    self: OdinId?,
    countMyUnsent: Boolean = false,
): Retracted {
    val lost = mutableMapOf<Uuid, Set<String>?>()
    for (retraction in messages) {
        val counted = retraction.isOnServer || (countMyUnsent && retraction.isPendingSend && retraction.isPostedBy(self))
        if (retraction.isDeleted || !counted) continue
        val retracts = retraction.momentDescriptor()?.retracts ?: continue
        val moment = find(retracts) ?: continue
        val descriptor = moment.momentDescriptor()?.takeUnless { it.isRetraction } ?: continue
        val owner = descriptor.target?.let { find(it) ?: continue } ?: moment
        val ownerId = owner.postedBy(self) ?: continue
        if (retraction.postedBy(self) != ownerId) continue
        val keys = retraction.momentDescriptor()?.keys?.toSet()
        lost[moment.id] = if (moment.id !in lost) keys else lost[moment.id]?.let { prev -> keys?.let { prev + it } }
    }
    return lost
}

internal fun Retracted.takes(momentId: Uuid, key: String): Boolean =
    containsKey(momentId) && this[momentId].let { it == null || key in it }

internal fun Retracted.takesWhole(momentId: Uuid): Boolean = containsKey(momentId) && this[momentId] == null

/** Null keys name every item. */
internal fun List<String>?.covers(key: String): Boolean = this == null || key in this

// The server leaves originalAuthor off my own messages.
internal fun MessageUiModel.creditedTo(self: OdinId?): OdinId? = if (isFromActiveUser(self)) self else originalAuthor

// Who posted it in this chat, a forwarder for a forward; the server leaves the sender off my own messages. Null: nobody known.
fun MessageUiModel.postedBy(self: OdinId?): OdinId? = sender ?: if (isFromActiveUser(self)) self else originalAuthor

fun MessageUiModel.isPostedBy(self: OdinId?): Boolean = postedBy(self)?.let { it == self } == true

internal fun MessageUiModel.momentDescriptor(): MomentDescriptor? = (messageContent as? MessageContent.Moment)?.descriptor

/** A shared moment taken back, as the plain photo message it is now; anything else as it is. */
internal fun MessageUiModel.asShownMessage(): MessageUiModel {
    val descriptor = momentDescriptor()?.takeIf { it.isRetractedShare } ?: return this
    return copy(messageContent = null, content = descriptor.description.orEmpty())
}

/** The moments the chat window leaves out, and the shared ones it shows as plain photo messages. */
internal data class MomentsInWindow(val leftOut: Set<Uuid>, val plain: Set<Uuid>)

/**
 * Left out: deleted moments, retractions, and marks I hid, wholly retracted, or whose loaded target is deleted or
 * has lost the chosen media (one outside [window] still counts). Plain: shared moments retracted, hidden or wholly
 * retracted by their owner.
 */
internal fun momentsInWindow(window: List<MessageUiModel>, self: OdinId?): MomentsInWindow {
    if (window.none { it.dataType == ChatProtocol.ChatMomentMessageDataType }) return MomentsInWindow(emptySet(), emptySet())
    val byId = window.associateBy { it.id }
    val retracted = honouredRetractions(window, byId::get, self)
    val leftOut = HashSet<Uuid>()
    val plain = HashSet<Uuid>()
    for (message in window) {
        if (message.dataType != ChatProtocol.ChatMomentMessageDataType) continue
        if (message.isDeleted) {
            leftOut += message.id
            continue
        }
        val descriptor = message.momentDescriptor() ?: continue
        val gone = message.isMomentHidden || retracted.takesWhole(message.id)
        when {
            // An unsent retraction keeps its bubble, with retry.
            descriptor.isRetraction -> if (message.isOnServer) leftOut += message.id
            descriptor.target == null -> {
                val takenBack = descriptor.isRetractedShare || gone ||
                    (message.id in retracted && message.momentMedia().all { retracted.takes(message.id, it.key) })
                if (takenBack) plain += message.id
            }
            gone -> leftOut += message.id
            else -> {
                val target = byId[descriptor.target] ?: continue
                val left = target.momentMedia().any { descriptor.keys.covers(it.key) && !retracted.takes(message.id, it.key) }
                if (target.isDeleted || !left) leftOut += message.id
            }
        }
    }
    return MomentsInWindow(leftOut, plain)
}

/** The replies among [messages] quoting one of [ids], by the id quoted; not deleted and not past the exit cutoff. */
internal fun repliesIn(messages: List<MessageUiModel>, ids: Set<Uuid>, exitedAt: Instant?): Map<Uuid, List<MessageUiModel>> =
    messages
        .filter { !it.isDeleted && !it.isHiddenByExit(exitedAt) }
        .mapNotNull { reply -> reply.messageAppData.replyPreview?.replyUniqueId?.takeIf { it in ids }?.let { it to reply } }
        .groupBy({ it.first }, { it.second })

/** What makes two moments' items the same picture: its source hash, else the payload itself. */
fun momentMediaKey(sourceHash: Uuid?, sourceMessageId: Uuid, payloadKey: String): Any =
    sourceHash ?: (sourceMessageId to payloadKey)

// A typed kind's images are its own art (an event cover, a location map), not photos shared into the chat.
internal fun MessageUiModel.momentMedia(): List<PayloadDescriptor> =
    if (messageContent != null && messageContent !is MessageContent.Moment) emptyList()
    else replyQuoteConversationMediaPayloads().filter {
        it.key != ChatProtocol.PAYLOAD_KEY_LOCATION && it.isVisualMedia() && it.imageFile()?.isSticker != true
    }

/** A moment message's own hashes ride in its descriptor. */
internal fun MessageUiModel.sourceHashes(): Map<String, Uuid> =
    momentDescriptor()?.sourceHashes ?: messageAppData.sourceHashes
