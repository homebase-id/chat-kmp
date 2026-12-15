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
import id.homebase.core.settings.DeveloperPreferences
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

internal sealed interface MomentChats {
    data class In(val conversationId: Uuid) : MomentChats
    data class OneOnOnes(val people: List<OdinId>) : MomentChats
    data object NoteToSelf : MomentChats
}

/**
 * The chat of [audience] (everyone the moment went to but me): the chat it was shared from when I still have it,
 * else the earliest group of exactly them, else each one's 1:1; a moment shared with nobody goes to my notes.
 */
internal fun momentChats(
    audience: Set<OdinId>,
    sharedFrom: Uuid?,
    conversations: List<ConversationUiModel>,
    self: OdinId,
): MomentChats {
    sharedFrom?.takeIf { id -> conversations.any { it.id == id } }?.let { return MomentChats.In(it) }
    if (audience.isEmpty()) return MomentChats.NoteToSelf
    if (audience.size > 1) groupsOf(audience, conversations, self).firstOrNull()?.let { return MomentChats.In(it) }
    return MomentChats.OneOnOnes(audience.sortedBy { it.domainName })
}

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
    private val developerPreferences: DeveloperPreferences,
    private val optionalDriveActivation: OptionalDriveActivation,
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
            combine(
                developerPreferences.momentsInChatEnabled,
                optionalDriveActivation.isActivatedFlow(momentsLabeledDrive),
                conversationStream.conversations.map { it.dataReady },
            ) { on, mounted, ready -> on && mounted && ready }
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
            .filter { it.conversationState == ConversationState.Active || it.conversationState == ConversationState.Archived }
        val moments = read(MomentsProtocol.MomentPostFileType).sortedBy { it.fileMetadata.created.milliseconds }
        val myComments = read(MomentsProtocol.MomentCommentFileType)
            .filter { it.fileMetadata.senderOdinId == null }
            .groupBy { it.fileMetadata.appData.groupId }
        val reactionsCarried = reactionsCarried().toMutableSet()
        val reactionsBefore = reactionsCarried.size
        var anyWaiting = false
        for (file in moments) {
            val moment = file.toFeedItem() ?: continue
            val author = moment.senderOdinId
            val sharedFrom = (moment.source as? MomentSource.Conversation)?.conversationId
            val audience = moment.recipients.toSet() + listOfNotNull(author) - self
            val chats = attempt("carrying moment ${moment.id}") {
                if (author == null) carry(file, moment, audience, sharedFrom, conversations, self)
                else chatsOfOthersMoment(author, audience, sharedFrom, conversations, self)
            } ?: continue
            val arrived = chats.flatMap { chatMessageStream.getMessages(listOf(carriedMomentId(moment.id, it)), it).records }
                .filterNot { it.isDeleted }
            if (arrived.isEmpty()) {
                anyWaiting = true
                continue
            }
            if (moment.id !in reactionsCarried && moment.ownReactions.isNotEmpty()) {
                if (carryReactions(moment.ownReactions.toSet(), arrived)) reactionsCarried += moment.id
            }
            myComments[moment.id].orEmpty().forEach { comment -> carryComment(comment, arrived) }
        }
        if (reactionsCarried.size != reactionsBefore) {
            databaseManager.keyValue.upsertValue(REACTIONS_CARRIED_KEY, reactionsCarried.joinToString("\n").encodeToByteArray())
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
            MomentChats.NoteToSelf -> {
                conversationService.ensureNoteToSelfExists()
                listOf(ChatProtocol.ConversationWithYourselfId)
            }
            // Looked up first: creating one asks the server.
            is MomentChats.OneOnOnes -> home.people.map { person ->
                XorIdUtil.getNewXorId(self.domainName, person.domainName).takeIf { id -> conversations.any { it.id == id } }
                    ?: conversationService.oneOnOneConversationId(person)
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
        } != null
    }

    private suspend fun carryComment(comment: HomebaseFile, arrived: List<MessageUiModel>) {
        val commentId = comment.fileMetadata.appData.uniqueId ?: return
        val text = comment.fileMetadata.appData.content?.let {
            runCatching { OdinSystemSerializer.deserialize<MomentCommentContent>(it) }.getOrNull()
        }?.body?.takeIf { it.isNotBlank() } ?: return
        // A reply I deleted keeps its row, so it isn't sent again.
        for (moment in arrived) {
            val messageId = carriedCommentId(commentId, moment.conversationId)
            if (chatMessageStream.getMessageFile(messageId) != null) continue
            attempt("comment $commentId") {
                sender.carryOverComment(messageId, moment, text, UnixTimeUtc(comment.fileMetadata.appData.userDate ?: comment.fileMetadata.created.milliseconds))
            }
        }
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
        databaseManager.keyValue.selectByKey(REACTIONS_CARRIED_KEY) { _, data -> data }?.decodeToString()
            ?.lineSequence()?.mapNotNull { Uuid.parseOrNull(it) }?.toSet().orEmpty()

    private companion object {
        const val TAG = "MomentsMigration"
        const val PAGE = 500
        const val REACTION_SCOPE = "moment-carry"
        // In the Moments namespace (MomentsPreferences): moments whose reactions of mine went into chat, on this device.
        val REACTIONS_CARRIED_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0205")
    }
}
