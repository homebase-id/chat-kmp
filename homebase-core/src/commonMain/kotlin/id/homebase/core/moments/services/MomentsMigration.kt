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

/** Where a moment from the Moments app goes in chat, as its author decides. */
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
 * Carries the Moments app's moments into chat (M1): each moment I posted becomes a moment message in its chats
 * ([momentChats]), and my reactions and comments on any moment follow it there once it has arrived. Every message
 * id is derived from the moment's, so a run on another device, or a second run, makes nothing twice. Runs while
 * moments in chat is on and the moments drive is mounted, at start and after each sync of either drive.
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

    fun start() {
        if (started) return
        started = true
        val drivesSynced = eventBus.events
            .filter { it is BackendEvent.DriveEvent.Stopped && it.totalCount > 0 && it.driveId in setOf(momentsDrive, chatTargetDrive.alias) }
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
                .collect {
                    try {
                        run()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.w(tag = TAG, throwable = e) { "Moments migration run failed" }
                    }
                }
        }
    }

    internal suspend fun run() {
        val self = credentialsManager.getActiveDomain() ?: return
        val conversations = conversationStream.conversations.value.items
            .filter { it.conversationState == ConversationState.Active || it.conversationState == ConversationState.Archived }
        val moments = read(MomentsProtocol.MomentPostFileType).sortedBy { it.fileMetadata.created.milliseconds }
        val myComments = read(MomentsProtocol.MomentCommentFileType)
            .filter { it.fileMetadata.senderOdinId == null }
            .groupBy { it.fileMetadata.appData.groupId }
        val reactionsCarried = reactionsCarried()
        var carried = 0
        for (file in moments) {
            val moment = file.toFeedItem() ?: continue
            val content = file.momentContent()
            val sharedFrom = (content?.source as? MomentSource.Conversation)?.conversationId
            val author = moment.senderOdinId
            val chats = try {
                if (author == null) {
                    carry(file, moment, content, sharedFrom, conversations, self)
                } else {
                    val audience = content?.recipients.orEmpty().toSet() + author - self
                    chatsOfOthersMoment(author, audience, sharedFrom, conversations, self)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(tag = TAG, throwable = e) { "Couldn't carry moment ${moment.id} into chat" }
                continue
            }
            val arrived = chats.flatMap { chatMessageStream.getMessages(listOf(carriedMomentId(moment.id, it)), it).records }
                .filterNot { it.isDeleted }
            if (arrived.isEmpty()) continue
            carried++
            if (moment.id !in reactionsCarried && moment.ownReactions.isNotEmpty()) {
                if (carryReactions(moment.ownReactions.toSet(), arrived)) markReactionsCarried(moment.id)
            }
            myComments[moment.id].orEmpty().forEach { comment -> carryComment(comment, arrived) }
        }
        Logger.i(tag = TAG) { "Moments migration: ${moments.size} moments read, $carried in chat" }
    }

    /** Sends my [moment] to each of its chats that doesn't have it yet; gives those chats. */
    private suspend fun carry(
        file: HomebaseFile,
        moment: MomentFeedItem,
        content: MomentPostContent?,
        sharedFrom: Uuid?,
        conversations: List<ConversationUiModel>,
        self: OdinId,
    ): List<Uuid> {
        val audience = content?.recipients.orEmpty().toSet() - self
        val chats = when (val home = momentChats(audience, sharedFrom, conversations, self)) {
            is MomentChats.In -> listOf(home.conversationId)
            MomentChats.NoteToSelf -> {
                conversationService.ensureNoteToSelfExists()
                listOf(ChatProtocol.ConversationWithYourselfId)
            }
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
        val add = emojis - message.ownReactions.toSet()
        add.isEmpty() || runStep("reactions on ${message.id}") {
            actions.setReactions(message.conversationId, message.id, ReactionSetChange(scope = REACTION_SCOPE, add = add, remove = emptySet()))
        }
    }

    private suspend fun carryComment(comment: HomebaseFile, arrived: List<MessageUiModel>) {
        val commentId = comment.fileMetadata.appData.uniqueId ?: return
        val text = comment.fileMetadata.appData.content?.let {
            runCatching { OdinSystemSerializer.deserialize<MomentCommentContent>(it) }.getOrNull()
        }?.body?.takeIf { it.isNotBlank() } ?: return
        for (moment in arrived) {
            val messageId = carriedCommentId(commentId, moment.conversationId)
            if (chatMessageStream.getMessageFile(messageId) != null) continue
            runStep("comment $commentId") {
                sender.carryOverComment(messageId, moment, text, UnixTimeUtc(comment.fileMetadata.appData.userDate ?: comment.fileMetadata.created.milliseconds))
            }
        }
    }

    private suspend fun runStep(what: String, block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "Moments migration: $what failed" }
        false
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

    private suspend fun markReactionsCarried(momentId: Uuid) {
        val ids = reactionsCarried() + momentId
        databaseManager.keyValue.upsertValue(REACTIONS_CARRIED_KEY, ids.joinToString("\n").encodeToByteArray())
    }

    private companion object {
        const val TAG = "MomentsMigration"
        const val PAGE = 500
        const val REACTION_SCOPE = "moment-carry"
        // The Moments namespace (MomentsPreferences): moments whose reactions of mine went into chat, on this device.
        val REACTIONS_CARRIED_KEY: Uuid = Uuid.parse("00000000-0000-0000-0000-0000000a0205")
    }
}

private fun HomebaseFile.momentContent(): MomentPostContent? = fileMetadata.appData.content?.let { raw ->
    runCatching { OdinSystemSerializer.deserialize<MomentPostContent>(raw) }.getOrNull()
}
