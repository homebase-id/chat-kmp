package id.homebase.core.moments.services

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.DriveState
import id.homebase.api.sync.DriveSyncManager
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.QueryBatch
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.moments.carriedCommentId
import id.homebase.chat.moments.carriedMomentId
import id.homebase.chat.moments.carryOverComment
import id.homebase.chat.services.ChatMessageActionService
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.ChatMessageStream
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.ReactionSetChange
import id.homebase.chat.services.XorIdUtil
import id.homebase.chat.services.convo.ConversationService
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.config.momentsLabeledDrive
import id.homebase.core.sync.OptionalDriveActivation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid
import id.homebase.chat.services.outbox.MutationOutcome
import kotlinx.coroutines.flow.scan

internal sealed interface MomentChats {
    data class In(val conversationId: Uuid) : MomentChats
    data class OneOnOnes(val people: List<OdinId>) : MomentChats
    data object NoteToSelf : MomentChats
    /** Its chat is one I left or deleted: the moment stays out of chat rather than reopening it. */
    data object Gone : MomentChats
}

/**
 * The chat of [audience] (everyone the moment went to but me): the chat it was shared from when I still have it,
 * else the earliest group of exactly them, else each one's 1:1; a moment shared with nobody goes to my notes.
 * [conversations] are all of mine in any state; one I left or deleted is [MomentChats.Gone], never reopened.
 */
internal fun momentChats(
    audience: Set<OdinId>,
    sharedFrom: Uuid?,
    conversations: List<ConversationUiModel>,
    self: OdinId,
): MomentChats {
    val live = conversations.filter { it.isLive() }
    sharedFrom?.let { id ->
        if (live.any { it.id == id }) return MomentChats.In(id)
        if (conversations.any { it.id == id }) return MomentChats.Gone
    }
    if (audience.isEmpty()) return MomentChats.NoteToSelf
    if (audience.size > 1) {
        groupsOf(audience, live, self).firstOrNull()?.let { return MomentChats.In(it) }
        if (groupsOf(audience, conversations, self).isNotEmpty()) return MomentChats.Gone
    }
    return MomentChats.OneOnOnes(audience.sortedBy { it.domainName })
}

internal fun ConversationUiModel.isLive() =
    conversationState == ConversationState.Active || conversationState == ConversationState.Archived

/** Mine: no sender, and no other original author (a sender can go missing on one that came in). */
internal fun HomebaseFile.isMine(self: OdinId) =
    fileMetadata.senderOdinId == null && fileMetadata.originalAuthor.let { it == null || it == self }

/** Every chat [author]'s moment to [audience] (all but me, the author included) can have gone to, seen from my side. */
internal fun chatsOfOthersMoment(
    author: OdinId,
    audience: Set<OdinId>,
    sharedFrom: Uuid?,
    conversations: List<ConversationUiModel>,
    self: OdinId,
): List<Uuid> = (listOfNotNull(sharedFrom) + groupsOf(audience, conversations, self) +
    XorIdUtil.getNewXorId(self.domainName, author.domainName)).distinct()

private fun groupsOf(audience: Set<OdinId>, conversations: List<ConversationUiModel>, self: OdinId): List<Uuid> =
    conversations.filter { it.isGroup && it.participants.toSet() - self == audience }
        .sortedWith(compareBy({ it.fileCreated }, { it.id.toString() }))
        .map { it.id }

/**
 * Carries the Moments app's moments into chat, with my reactions and comments. Every id is derived from the moment's,
 * so another device's run, or a second one, makes nothing twice.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MomentsMigration(
    private val databaseManager: DatabaseManager,
    private val credentialsManager: CredentialsManager,
    private val eventBus: EventBus,
    private val conversationStream: ConversationStream,
    private val conversationService: ConversationService,
    private val chatMessageStream: ChatMessageStream,
    private val sender: ChatMessageSenderService,
    private val actions: ChatMessageActionService,
    private val optionalDriveActivation: OptionalDriveActivation,
    private val driveSyncManager: DriveSyncManager,
    private val scope: CoroutineScope,
) {
    private val momentsDrive = momentsLabeledDrive.drive.alias
    private var started = false

    // A chat sync only matters while a moment of someone else's waits for its message to arrive.
    private var waiting = true

    fun start() {
        if (started) return
        started = true
        val drivesSynced = eventBus.events
            .filter {
                it is BackendEvent.DriveEvent.Stopped && it.totalCount > 0 &&
                    (it.driveId == momentsDrive || (waiting && it.driveId == chatTargetDrive.alias))
            }
            .map { }
        scope.launch {
            // A first full sync, not just some rows: a chat still missing would send the moment to the wrong ones.
            val chatsSynced = driveSyncManager.driveStatuses
                .map { it[chatTargetDrive.alias]?.state is DriveState.Completed }
                .scan(false) { synced, now -> synced || now }
            combine(
                optionalDriveActivation.isActivatedFlow(momentsLabeledDrive),
                conversationStream.conversations.map { it.dataReady },
                chatsSynced,
            ) { mounted, ready, synced -> mounted && ready && synced }
                .distinctUntilChanged()
                .flatMapLatest { runs -> if (runs) merge(flowOf(Unit), drivesSynced) else emptyFlow() }
                .conflate()
                .collect { attempt("run") { waiting = run() } }
        }
    }

    /** Carries what it can; true when something still waits for a message to arrive. */
    internal suspend fun run(): Boolean {
        val self = credentialsManager.getActiveDomain() ?: return false
        val conversations = conversationStream.conversations.value.items
        val live = conversations.filter { it.isLive() }
        val moments = read(MomentsProtocol.MomentPostFileType).sortedBy { it.fileMetadata.created.milliseconds }
        val myComments = read(MomentsProtocol.MomentCommentFileType)
            .filter { it.isMine(self) }
            .groupBy { it.fileMetadata.appData.groupId }
        val reactionsCarried = reactionsCarried().toMutableSet()
        val reactionsBefore = reactionsCarried.size
        val done = done().toMutableSet()
        val doneBefore = done.size
        var anyWaiting = false
        for (file in moments) {
            val moment = file.toFeedItem() ?: continue
            val comments = myComments[moment.id].orEmpty()
            // Keyed by the comment count, so a comment added in the Moments app later still carries.
            val doneKey = "${moment.id}:${comments.size}"
            if (doneKey in done) continue
            val mine = file.isMine(self)
            val author = moment.senderOdinId
            if (!mine && author == null) continue
            val sharedFrom = (moment.source as? MomentSource.Conversation)?.conversationId
            val audience = moment.recipients.toSet() + listOfNotNull(author) - self
            val chats = attempt("carrying moment ${moment.id}") {
                if (mine) carry(file, moment, audience, sharedFrom, conversations, self)
                else chatsOfOthersMoment(author!!, audience, sharedFrom, live, self)
            } ?: continue
            if (chats.isEmpty()) {
                done += doneKey
                continue
            }
            val rows = chats.flatMap { chatMessageStream.getMessages(listOf(carriedMomentId(moment.id, it)), it).records }
            if (rows.isEmpty()) {
                anyWaiting = true
                continue
            }
            // A carried moment I deleted in chat keeps its row: it has arrived, and stays gone.
            val arrived = rows.filterNot { it.isDeleted }
            var finished = true
            if (moment.id !in reactionsCarried && moment.ownReactions.isNotEmpty() && arrived.isNotEmpty()) {
                if (carryReactions(moment.ownReactions.toSet(), arrived)) reactionsCarried += moment.id else finished = false
            }
            comments.forEach { comment -> if (!carryComment(comment, arrived)) finished = false }
            if (finished) done += doneKey
        }
        if (reactionsCarried.size != reactionsBefore) {
            databaseManager.keyValue.upsertValue(REACTIONS_CARRIED_KEY, reactionsCarried.joinToString("\n").encodeToByteArray())
        }
        if (done.size != doneBefore) {
            databaseManager.keyValue.upsertValue(DONE_KEY, done.joinToString("\n").encodeToByteArray())
        }
        return anyWaiting
    }

    private suspend fun carry(
        file: HomebaseFile,
        moment: MomentFeedItem,
        audience: Set<OdinId>,
        sharedFrom: Uuid?,
        conversations: List<ConversationUiModel>,
        self: OdinId,
    ): List<Uuid> {
        val chats = when (val home = momentChats(audience, sharedFrom, conversations, self)) {
            is MomentChats.In -> listOf(home.conversationId)
            MomentChats.Gone -> emptyList()
            MomentChats.NoteToSelf -> {
                conversationService.ensureNoteToSelfExists()
                listOf(ChatProtocol.ConversationWithYourselfId)
            }
            // Looked up first: creating one asks the server. One I deleted is left deleted.
            is MomentChats.OneOnOnes -> home.people.mapNotNull { person ->
                val id = XorIdUtil.getNewXorId(self.domainName, person.domainName)
                val existing = conversations.firstOrNull { it.id == id }
                when {
                    existing == null -> conversationService.oneOnOneConversationId(person)
                    existing.isLive() -> id
                    else -> null
                }
            }
        }
        val missing = chats.map { carriedMomentId(moment.id, it) to it }
            .filter { (messageId, _) -> chatMessageStream.getMessageFile(messageId) == null }
        if (missing.isNotEmpty()) {
            sender.carryOverMoment(file, moment.description, missing, UnixTimeUtc(moment.createdMs))
            Logger.i(tag = TAG) { "Carried moment ${moment.id} into ${missing.size} chat(s)" }
        }
        return chats
    }

    private suspend fun carryReactions(emojis: Set<String>, arrived: List<MessageUiModel>): Boolean = arrived.all { message ->
        val add = emojis - message.ownReactions
        add.isEmpty() || attempt("reactions on ${message.id}") {
            actions.setReactions(message.conversationId, message.id, ReactionSetChange(scope = REACTION_SCOPE, add = add, remove = emptySet()))
        } == MutationOutcome.Queued
    }

    /** False when a send failed and should be tried again. */
    private suspend fun carryComment(comment: HomebaseFile, arrived: List<MessageUiModel>): Boolean {
        val commentId = comment.fileMetadata.appData.uniqueId ?: return true
        val text = comment.fileMetadata.appData.content?.let {
            runCatching { OdinSystemSerializer.deserialize<MomentCommentContent>(it) }.getOrNull()
        }?.body?.takeIf { it.isNotBlank() } ?: return true
        var sent = true
        // A reply I deleted keeps its row, so it isn't sent again.
        for (moment in arrived) {
            val messageId = carriedCommentId(commentId, moment.conversationId)
            if (chatMessageStream.getMessageFile(messageId) != null) continue
            attempt("comment $commentId") {
                sender.carryOverComment(messageId, moment, text, UnixTimeUtc(comment.fileMetadata.appData.userDate ?: comment.fileMetadata.created.milliseconds))
            } ?: run { sent = false }
        }
        return sent
    }

    private suspend fun <T> attempt(what: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "Moments migration: $what failed" }
        null
    }

    private suspend fun read(fileType: Int): List<HomebaseFile> {
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return emptyList()
        val files = mutableListOf<HomebaseFile>()
        var cursor: QueryBatchCursor? = null
        do {
            val page = QueryBatch(identityId).queryBatchAsync(
                dbm = databaseManager,
                driveId = momentsDrive,
                noOfItems = PAGE,
                cursor = cursor,
                sortOrder = QueryBatchSortOrder.NewestFirst,
                sortField = QueryBatchSortField.CreatedDate,
                fileSystemType = 0,
                filetypesAnyOf = listOf(fileType),
            )
            files += page.records.filterNot { it.isSoftDeleted() }
            cursor = page.cursor
        } while (page.hasMoreRows)
        return files
    }

    private suspend fun reactionsCarried(): Set<Uuid> =
        lines(REACTIONS_CARRIED_KEY).mapNotNull { Uuid.parseOrNull(it) }.toSet()

    private suspend fun done(): Set<String> = lines(DONE_KEY).toSet()

    private suspend fun lines(key: Uuid): List<String> =
        databaseManager.keyValue.selectByKey(key) { _, data -> data }?.decodeToString()
            ?.lines()?.filter { it.isNotBlank() }.orEmpty()

    private companion object {
        const val TAG = "MomentsMigration"
        const val PAGE = 500
        const val REACTION_SCOPE = "moment-carry"
        // In the Moments namespace (MomentsPreferences): moments whose reactions of mine went into chat, on this device.
        val REACTIONS_CARRIED_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0205")
        // Moments fully carried on this device, as "<moment id>:<my comment count>", skipped on later runs.
        val DONE_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0206")
    }
}
