package id.homebase.chat.moments

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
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
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.contacts.ContactService
import id.homebase.core.settings.DeveloperPreferences
import id.homebase.core.util.receivedSaveName
import id.homebase.resources.MR
import id.homebase.resources.you
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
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

    suspend fun isHandled(momentId: Uuid, payloadKey: String): Boolean

    suspend fun markHandled(momentId: Uuid, payloadKey: String)
}

/** The moment messages on this device, as chat shows them. */
interface MomentMessages {
    /** The newest moments, of every chat. */
    suspend fun recent(): List<MessageUiModel>

    suspend fun of(conversationId: Uuid, ids: List<Uuid>): List<MessageUiModel>
}

/**
 * Copies each new moment's photos and videos into Photos (PHOTOS_SYNC.md section 3.6): once per item and device,
 * only moments the server created after Photos was first ready here, and only for chats whose setting is on.
 */
class MomentPhotoCopier(
    private val library: MomentPhotoLibrary,
    private val enabled: () -> Boolean,
    private val ledger: MomentCopyLedger,
    private val messages: MomentMessages,
    private val conversationOf: (Uuid) -> ConversationUiModel?,
    private val albumNameOf: suspend (ConversationUiModel) -> String,
    private val writer: (source: MessageUiModel, payload: PayloadDescriptor) -> suspend (path: String) -> Boolean,
    private val now: () -> Long,
) {
    // One run at a time: two would both find an item unhandled and copy it twice.
    private val runLock = Mutex()

    /** No backfill: moments the server created before Photos was first set up here are never copied. */
    suspend fun photosSetUp() = runLock.withLock {
        if (ledger.copiesSince() == null) ledger.startCopying(now())
    }

    suspend fun copy(moments: List<MessageUiModel>) = runLock.withLock {
        if (!enabled() || moments.isEmpty() || !library.isReady()) return@withLock
        val since = ledger.copiesSince() ?: now().also { ledger.startCopying(it) }
        for ((conversationId, inChat) in moments.groupBy { it.conversationId }) {
            val fresh = inChat.filter {
                it.dataType == ChatProtocol.ChatMomentMessageDataType && !it.isDeleted && !it.isPendingSend && !it.isFailedSend &&
                    it.created.toEpochMilliseconds() >= since
            }
            if (fresh.isEmpty()) continue
            val conversation = conversationOf(conversationId) ?: continue
            val targetIds = fresh.mapNotNull { (it.messageContent as? MessageContent.Moment)?.descriptor?.target }.distinct()
            val targets = if (targetIds.isEmpty()) emptyMap() else messages.of(conversationId, targetIds).associateBy { it.id }
            for (moment in resolveMoments(fresh, targets)) copy(moment, conversation)
        }
    }

    private suspend fun copy(moment: ChatMoment, conversation: ConversationUiModel) {
        for (payload in moment.payloads) {
            if (ledger.isHandled(moment.momentMessageId, payload.key)) continue
            if (!conversation.copiesMomentsToPhotos) {
                ledger.markHandled(moment.momentMessageId, payload.key)
                continue
            }
            val sentAtMs = moment.source.userDate.toEpochMilliseconds()
            val item = MomentCopyItem(
                albumId = conversation.id,
                albumName = albumNameOf(conversation),
                sourceHash = moment.sourceHashes[payload.key],
                sentAtMs = sentAtMs,
                fileName = payload.receivedSaveName(sentAtMs),
                write = writer(moment.source, payload),
            )
            try {
                val outcome = library.copy(item)
                ledger.markHandled(moment.momentMessageId, payload.key)
                Logger.i(tag = TAG) { "${payload.key} of moment ${moment.momentMessageId}: $outcome" }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Left unhandled, so the next trigger tries it again.
                Logger.w(tag = TAG, throwable = e) { "couldn't copy ${payload.key} of moment ${moment.momentMessageId}" }
            }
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

    private companion object {
        const val TAG = "MomentPhotoCopy"
    }
}

/** The copier on the chat drive's events: what arrives, a sync round's end, an own send, and the start. */
class MomentPhotoCopyService(
    private val library: MomentPhotoLibrary?,
    private val credentialsManager: CredentialsManager,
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

    private val messages = object : MomentMessages {
        override suspend fun recent(): List<MessageUiModel> {
            val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return emptyList()
            val files = QueryBatch(identityId).queryBatchAsync(
                dbm = dbm,
                driveId = chatDrive,
                noOfItems = RECENT_SCAN_LIMIT,
                fileSystemType = 0,
                fileState = FileStateFilter.Active,
                filetypesAnyOf = listOf(ChatProtocol.MessageFileType),
                datatypesAnyOf = listOf(ChatProtocol.ChatMomentMessageDataType),
            ).records
            return files.groupBy({ it.fileMetadata.appData.groupId }, { it.fileMetadata.appData.uniqueId })
                .flatMap { (conversationId, ids) -> if (conversationId == null) emptyList() else of(conversationId, ids.filterNotNull()) }
        }

        override suspend fun of(conversationId: Uuid, ids: List<Uuid>): List<MessageUiModel> =
            if (ids.isEmpty()) emptyList() else chatMessageStream.getMessages(ids, conversationId).records
    }

    private val copier = library?.let {
        MomentPhotoCopier(
            library = it,
            enabled = { developerPreferences.momentsInChatEnabled.value },
            ledger = DbMomentCopyLedger(dbm),
            messages = messages,
            conversationOf = conversationStream::getConversationById,
            albumNameOf = ::albumNameOf,
            writer = ::writer,
            now = { kotlin.time.Clock.System.now().toEpochMilliseconds() },
        )
    }

    @OptIn(FlowPreview::class)
    fun start() {
        val copier = copier ?: return
        val library = library ?: return
        scope.launch {
            library.setUp.filter { it }.collect { guarded { copier.photosSetUp() } }
        }
        scope.launch { guarded { copier.copy(messages.recent()) } }
        scope.launch {
            eventBus.events.collect { event ->
                when (event) {
                    is BackendEvent.DataEvent.BatchReceived -> {
                        if (event.driveId != chatDrive) return@collect
                        val moments = event.batchData.filter { it.fileMetadata.appData.dataType == ChatProtocol.ChatMomentMessageDataType }
                        if (moments.isEmpty()) return@collect
                        scope.launch {
                            guarded {
                                copier.copy(
                                    moments.groupBy({ it.fileMetadata.appData.groupId }, { it.fileMetadata.appData.uniqueId })
                                        .flatMap { (conversationId, ids) -> if (conversationId == null) emptyList() else messages.of(conversationId, ids.filterNotNull()) },
                                )
                            }
                        }
                    }

                    is BackendEvent.DriveEvent.Stopped -> {
                        if (event.driveId != chatDrive || event.totalCount == 0) return@collect
                        scope.launch { guarded { copier.copy(messages.recent()) } }
                    }

                    is BackendEvent.OutboxEvent.ItemCompleted -> {
                        if (event.driveId != chatDrive) return@collect
                        scope.launch { guarded { copier.copy(messages.recent()) } }
                    }

                    else -> {}
                }
            }
        }
        scope.launch {
            conversationStream.conversations.map { it.items }.debounce(RENAME_DEBOUNCE).collect { items -> guarded { copier.rename(items) } }
        }
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = "MomentPhotoCopy", throwable = e) { "moment copy pass failed" }
        }
    }

    private suspend fun albumNameOf(conversation: ConversationUiModel): String {
        val self = credentialsManager.getActiveCredentials()?.domain
        val others = conversation.participants.filter { it != self }.map(contactService::resolveByOdinId)
        return EnrichedConversationUiModel(conversation, others, missingConnections = emptyList()).getDisplayName(getString(MR.string.you))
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

    override suspend fun isHandled(momentId: Uuid, payloadKey: String): Boolean = dbm.momentPhotoCopy.isHandled(momentId.toString(), payloadKey)

    override suspend fun markHandled(momentId: Uuid, payloadKey: String) = dbm.momentPhotoCopy.markHandled(momentId.toString(), payloadKey)

    private companion object {
        val SINCE_KEY: Uuid = Uuid.parse("5e0c7a1b-94d2-4f3e-8a61-2b7d9c0e4f18")
    }
}
