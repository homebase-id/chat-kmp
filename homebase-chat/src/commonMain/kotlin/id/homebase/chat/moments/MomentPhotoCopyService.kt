package id.homebase.chat.moments

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.drives.query.TimeRowCursor
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.client.drives.FileStateFilter
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.payload.PayloadLocation
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.coroutines.ioDispatcher
import id.homebase.api.coroutines.supervisedScope
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.QueryBatch
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatMessageStream
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.chat.services.convo.ConversationEnricher
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.contacts.ContactService
import id.homebase.core.settings.DeveloperPreferences
import id.homebase.core.util.receivedSaveName
import id.homebase.resources.MR
import id.homebase.resources.you
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.resources.getString
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** What this device has handled, and since when it copies; kept on the device, wiped on sign-out. */
interface MomentCopyLedger {
    /** Null until Photos was first found ready on this device. */
    suspend fun copiesSince(): Long?

    suspend fun startCopying(atMs: Long)

    /** Each (moment, payload key) of [momentIds] handled already. */
    suspend fun handled(momentIds: List<Uuid>): Set<Pair<Uuid, String>>

    suspend fun markHandled(momentId: Uuid, payloadKey: String)
}

/**
 * Copies each new moment's photos and videos into Photos (PHOTOS_SYNC.md section 3.6): once per item and device,
 * only moments the server created after Photos was first ready here, and only for chats whose setting is on.
 */
class MomentPhotoCopier(
    private val library: MomentPhotoLibrary,
    private val enabled: () -> Boolean,
    private val ledger: MomentCopyLedger,
    private val messagesOf: suspend (conversationId: Uuid, ids: List<Uuid>) -> List<MessageUiModel>,
    private val conversationOf: (Uuid) -> ConversationUiModel?,
    private val albumNameOf: suspend (ConversationUiModel) -> String,
    private val writer: (source: MessageUiModel, payload: PayloadDescriptor) -> suspend (path: String) -> Boolean,
    private val now: () -> Long,
) {
    // One run at a time: two would both find an item unhandled and copy it twice.
    private val runLock = Mutex()

    val setUp: Flow<Boolean> get() = library.setUp

    /** No backfill: moments the server created before Photos was first set up here are never copied. */
    suspend fun photosSetUp() = runLock.withLock {
        if (ledger.copiesSince() == null) ledger.startCopying(now())
    }

    /** Copies what [read] gives, read only from the moments the server made since copying started. */
    suspend fun copy(read: suspend (sinceMs: Long) -> List<MessageUiModel>) = runLock.withLock {
        if (!enabled() || !library.isReady()) return@withLock
        val since = ledger.copiesSince() ?: now().also { ledger.startCopying(it) }
        val moments = read(since).filter {
            it.dataType == ChatProtocol.ChatMomentMessageDataType && !it.isDeleted && !it.isPendingSend && !it.isFailedSend &&
                it.created.toEpochMilliseconds() >= since
        }
        if (moments.isEmpty()) return@withLock
        val handled = ledger.handled(moments.map { it.id })
        var queued = false
        for ((conversationId, fresh) in moments.groupBy { it.conversationId }) {
            val conversation = conversationOf(conversationId) ?: continue
            val targetIds = fresh.mapNotNull { (it.messageContent as? MessageContent.Moment)?.descriptor?.target }.distinct()
            val targets = if (targetIds.isEmpty()) emptyMap() else messagesOf(conversationId, targetIds).associateBy { it.id }
            var albumName: String? = null
            for (moment in resolveMoments(fresh, targets)) for (payload in moment.payloads) {
                if ((moment.momentMessageId to payload.key) in handled) continue
                if (!conversation.copiesMomentsToPhotos) {
                    ledger.markHandled(moment.momentMessageId, payload.key)
                    continue
                }
                val name = albumName ?: albumNameOf(conversation).also { albumName = it }
                if (copy(moment, payload, conversation.id, name)) queued = true
            }
        }
        if (queued) library.send()
    }

    /** True when it queued something to send. */
    private suspend fun copy(moment: ChatMoment, payload: PayloadDescriptor, albumId: Uuid, albumName: String): Boolean {
        val sentAtMs = moment.source.userDate.toEpochMilliseconds()
        val item = MomentCopyItem(
            albumId = albumId,
            albumName = albumName,
            sourceHash = moment.sourceHashes[payload.key],
            sentAtMs = sentAtMs,
            fileName = payload.receivedSaveName(sentAtMs),
            write = writer(moment.source, payload),
        )
        return try {
            val outcome = library.copy(item)
            ledger.markHandled(moment.momentMessageId, payload.key)
            Logger.i(tag = TAG) { "${payload.key} of moment ${moment.momentMessageId}: $outcome" }
            outcome != MomentCopyOutcome.Skipped
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Left unhandled, so the next trigger tries it again.
            Logger.w(tag = TAG, throwable = e) { "couldn't copy ${payload.key} of moment ${moment.momentMessageId}" }
            false
        }
    }

    /** Renames each album whose chat is now named otherwise; [conversations] are the chats as listed. */
    suspend fun rename(conversations: List<ConversationUiModel>) {
        if (!enabled() || !library.isReady()) return
        val albums = library.albumNames()
        if (albums.isEmpty()) return
        for (conversation in conversations) {
            val current = albums[conversation.id] ?: continue
            val name = albumNameOf(conversation).takeIf { it.isNotBlank() } ?: continue
            if (name != current) library.rename(conversation.id, name)
        }
    }
}

/** The copier on the chat drive's events: what arrives, an own moment sent, and the start. */
class MomentPhotoCopyService(
    private val library: MomentPhotoLibrary?,
    private val credentialsManager: CredentialsManager,
    private val ownerSessionRepository: OwnerSessionRepository,
    private val dbm: DatabaseManager,
    private val eventBus: EventBus,
    private val payloadReader: PayloadReader,
    private val chatMessageStream: ChatMessageStream,
    private val conversationStream: ConversationStream,
    private val contactService: ContactService,
    private val developerPreferences: DeveloperPreferences,
) {
    private val scope: CoroutineScope = supervisedScope("moment-photo-copy", ioDispatcher)
    private val chatDrive = chatTargetDrive.alias
    private val enricher = ConversationEnricher()

    private val copier = library?.let {
        MomentPhotoCopier(
            library = it,
            enabled = { developerPreferences.momentsInChatEnabled.value },
            ledger = DbMomentCopyLedger(dbm),
            messagesOf = { conversationId, ids -> chatMessageStream.getMessages(ids, conversationId).records },
            conversationOf = conversationStream::getConversationById,
            albumNameOf = ::albumNameOf,
            writer = ::writer,
            now = { kotlin.time.Clock.System.now().toEpochMilliseconds() },
        )
    }

    @OptIn(FlowPreview::class)
    fun start() {
        val copier = copier ?: return
        scope.launch {
            copier.setUp.filter { it }.collect { guarded { copier.photosSetUp() } }
        }
        fun copyFrom(files: suspend (sinceMs: Long) -> List<HomebaseFile>) {
            scope.launch { guarded { copier.copy { since -> messagesOf(files(since)) } } }
        }
        copyFrom(::recentMoments)
        scope.launch {
            eventBus.events.collect { event ->
                when {
                    event is BackendEvent.DataEvent.BatchReceived && event.driveId == chatDrive -> {
                        val arrived = event.batchData.filter { it.fileMetadata.appData.dataType == ChatProtocol.ChatMomentMessageDataType }
                        if (arrived.isNotEmpty()) copyFrom { arrived }
                    }
                    // An own moment is left out while it's pending: copied once it's sent.
                    event is BackendEvent.OutboxEvent.ItemCompleted && event.driveId == chatDrive ->
                        copyFrom { listOfNotNull(sentMoment(event.uniqueId)) }
                }
            }
        }
        scope.launch {
            conversationStream.conversations.map { it.items }.debounce(RENAME_DEBOUNCE).collect { items -> guarded { copier.rename(items) } }
        }
    }

    private suspend fun recentMoments(sinceMs: Long): List<HomebaseFile> {
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return emptyList()
        return QueryBatch(identityId).queryBatchAsync(
            dbm = dbm,
            driveId = chatDrive,
            noOfItems = RECENT_SCAN_LIMIT,
            cursor = QueryBatchCursor(stop = TimeRowCursor(UnixTimeUtc(sinceMs - 1))),
            fileSystemType = 0,
            fileState = FileStateFilter.Active,
            filetypesAnyOf = listOf(ChatProtocol.MessageFileType),
            datatypesAnyOf = listOf(ChatProtocol.ChatMomentMessageDataType),
        ).records
    }

    private suspend fun sentMoment(uniqueId: Uuid): HomebaseFile? {
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return null
        return dbm.driveMainIndex.selectHomebaseFileByUnique(identityId, chatDrive, uniqueId)
            ?.takeIf { it.fileMetadata.appData.dataType == ChatProtocol.ChatMomentMessageDataType }
    }

    private suspend fun messagesOf(files: List<HomebaseFile>): List<MessageUiModel> =
        files.groupBy({ it.fileMetadata.appData.groupId }, { it.fileMetadata.appData.uniqueId }).flatMap { (conversationId, ids) ->
            val known = ids.filterNotNull()
            if (conversationId == null || known.isEmpty()) emptyList() else chatMessageStream.getMessages(known, conversationId).records
        }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "moment copy pass failed" }
        }
    }

    private suspend fun albumNameOf(conversation: ConversationUiModel): String {
        val session = ownerSessionRepository.user.value ?: return conversation.getDisplayName()
        val contacts = contactService.contacts.value.associateBy { it.odinId }
        return enricher.enrich(conversation, contacts, session).getDisplayName(getString(MR.string.you))
    }

    private fun writer(source: MessageUiModel, payload: PayloadDescriptor): suspend (String) -> Boolean = { path ->
        val iv = payload.iv
        iv != null && payloadReader.writePlayable(
            PayloadLocation.Own(chatDrive, source.fileId), payload, KeyHeader(iv.bytes, source.keyHeader.aesKey), path, cache = false,
        )
    }

    private companion object {
        // Moments are few: the newest hundred hold every one a sync round can bring.
        const val RECENT_SCAN_LIMIT = 100
        val RENAME_DEBOUNCE = 2.seconds
    }
}

private class DbMomentCopyLedger(private val dbm: DatabaseManager) : MomentCopyLedger {
    override suspend fun copiesSince(): Long? = dbm.keyValue.selectByKey(SINCE_KEY)?.data_?.decodeToString()?.toLongOrNull()

    override suspend fun startCopying(atMs: Long) {
        dbm.keyValue.upsertValue(SINCE_KEY, atMs.toString().encodeToByteArray())
    }

    override suspend fun handled(momentIds: List<Uuid>): Set<Pair<Uuid, String>> =
        dbm.autoSavedMedia.savedIn(momentIds.map { it.toString() }).mapNotNullTo(HashSet()) { (momentId, key) ->
            key.removePrefix(KEY_PREFIX).takeIf { key.startsWith(KEY_PREFIX) }?.let { Uuid.parse(momentId) to it }
        }

    override suspend fun markHandled(momentId: Uuid, payloadKey: String) = dbm.autoSavedMedia.markSaved(momentId.toString(), KEY_PREFIX + payloadKey)

    private companion object {
        val SINCE_KEY: Uuid = Uuid.parse("5e0c7a1b-94d2-4f3e-8a61-2b7d9c0e4f18")
        // The shared ledger's rows for this consumer: the auto-save keys its own by file id, unprefixed.
        const val KEY_PREFIX = "moment-photos/"
    }
}

private const val TAG = "MomentPhotoCopy"
