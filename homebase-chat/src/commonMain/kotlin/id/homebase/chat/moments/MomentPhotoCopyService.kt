package id.homebase.chat.moments

import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.query.QueryBatchCursor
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
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.contacts.ContactService
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.core.util.receivedSaveName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** What this device has handled; kept on the device, wiped on sign-out. */
interface MomentCopyLedger {
    /** Each (moment, payload key) of [momentIds] handled already. */
    suspend fun handled(momentIds: List<Uuid>): Set<Pair<Uuid, String>>

    suspend fun markHandled(momentId: Uuid, payloadKey: String)

    /** Those of [momentIds] whose every item was handled. */
    suspend fun done(momentIds: List<Uuid>): Set<Uuid>

    suspend fun markDone(momentId: Uuid)
}

/**
 * Copies each moment's photos and videos into Photos (PHOTOS_SYNC.md section 3.6): once per item and device, and
 * only for chats whose setting is on.
 */
class MomentPhotoCopier(
    private val library: MomentPhotoLibrary,
    private val ledger: MomentCopyLedger,
    private val messagesOf: suspend (conversationId: Uuid, ids: List<Uuid>) -> List<MessageUiModel>,
    /** Those of the ids on this device in any state, a deleted one too. */
    private val onDevice: suspend (ids: List<Uuid>) -> Set<Uuid>,
    private val conversationOf: (Uuid) -> ConversationUiModel?,
    /** Null while it can't be told yet: those chats' moments wait for the next scan. */
    private val albumNameOf: (ConversationUiModel) -> String?,
    private val writer: (source: MessageUiModel, payload: PayloadDescriptor) -> suspend (path: String) -> Boolean,
) {
    // One run at a time: two would both find an item unhandled and copy it twice.
    private val runLock = Mutex()

    val setUp: Flow<Boolean> get() = library.setUp

    suspend fun copy(read: suspend () -> List<MessageUiModel>) = runLock.withLock {
        if (!library.setUp.first()) return@withLock
        val found = read().filter {
            it.dataType == ChatProtocol.ChatMomentMessageDataType && !it.isDeleted && !it.isPendingSend
        }
        val done = ledger.done(found.map { it.id })
        val moments = found.filter { it.id !in done }
        if (moments.isEmpty() || !library.isReady()) return@withLock
        val handled = ledger.handled(moments.map { it.id })
        var queued = false
        for ((conversationId, fresh) in moments.groupBy { it.conversationId }) {
            val conversation = conversationOf(conversationId) ?: continue
            val (gone, shown) = fresh.partition { it.isFailedSend || it.isHiddenByExit(conversation.exitedAt) }
            val targetIds = shown.mapNotNull { it.descriptor()?.target }.distinct()
            val targets = if (targetIds.isEmpty()) emptyMap() else messagesOf(conversationId, targetIds).associateBy { it.id }
            val resolved = resolveMoments(shown, targets.filterValues { !it.isHiddenByExit(conversation.exitedAt) })
            val resolvedIds = resolved.mapTo(HashSet()) { it.momentMessageId }
            val synced = targets.keys + onDevice(targetIds - targets.keys)
            // Only a marked message not synced yet may still come; anything else left out never will.
            val never = gone + shown.filter { it.id !in resolvedIds && it.descriptor()?.target.let { target -> target == null || target in synced } }
            never.forEach { ledger.markDone(it.id) }
            val albumName = if (conversation.copiesMomentsToPhotos) albumNameOf(conversation) ?: continue else ""
            for (moment in resolved) {
                var complete = true
                for (payload in moment.payloads) {
                    if ((moment.momentMessageId to payload.key) in handled) continue
                    if (!conversation.copiesMomentsToPhotos) {
                        ledger.markHandled(moment.momentMessageId, payload.key)
                        continue
                    }
                    when (copy(moment, payload, conversation.id, albumName)) {
                        null -> complete = false
                        MomentCopyOutcome.Skipped -> Unit
                        else -> queued = true
                    }
                }
                if (complete) ledger.markDone(moment.momentMessageId)
            }
        }
        if (queued) library.send()
    }

    private fun MessageUiModel.descriptor() = (messageContent as? MessageContent.Moment)?.descriptor

    /** Null when it failed and is left to the next scan. */
    private suspend fun copy(moment: ChatMoment, payload: PayloadDescriptor, albumId: Uuid, albumName: String): MomentCopyOutcome? {
        val sentAtMs = moment.source.userDate.toEpochMilliseconds()
        val item = MomentCopyItem(
            albumId = albumId,
            albumName = albumName,
            sourceHash = moment.sourceHashes[payload.key],
            sourceMessageId = moment.source.id,
            payloadKey = payload.key,
            sentAtMs = sentAtMs,
            fileName = payload.receivedSaveName(sentAtMs),
            write = writer(moment.source, payload),
        )
        return try {
            val outcome = library.copy(item)
            ledger.markHandled(moment.momentMessageId, payload.key)
            Logger.i(tag = TAG) { "${payload.key} of moment ${moment.momentMessageId}: $outcome" }
            outcome
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Left unhandled, so the next trigger tries it again.
            Logger.w(tag = TAG, throwable = e) { "couldn't copy ${payload.key} of moment ${moment.momentMessageId}" }
            null
        }
    }

    /** Renames each album whose chat is now named otherwise; [conversations] are the chats as listed. */
    suspend fun rename(conversations: List<ConversationUiModel>) {
        if (!library.setUp.first()) return
        val albums = library.albumNames()
        val renamed = conversations.mapNotNull { conversation ->
            val current = albums[conversation.id] ?: return@mapNotNull null
            val name = albumNameOf(conversation)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            (conversation.id to name).takeIf { library.storedName(name) != current }
        }
        if (renamed.isEmpty() || !library.isReady()) return
        for ((id, name) in renamed) library.rename(id, name)
    }
}

/**
 * The copier on what can bring a moment to copy: a chat batch, a REST sync round, an own moment sent, Photos set up or
 * signed in again, the chats loaded, and the start. Each asks for one scan of every moment not yet done.
 */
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
    private val contactRepository: ContactRepository,
) {
    private val scope: CoroutineScope = supervisedScope("moment-photo-copy", ioDispatcher)
    private val chatDrive = chatTargetDrive.alias
    private val ledger = DbMomentCopyLedger(dbm)
    private val started = MutableStateFlow(false)
    // Asked for while one runs, the next scan runs once after it.
    private val scans = Channel<Unit>(Channel.CONFLATED)

    private val copier = library?.let {
        MomentPhotoCopier(
            library = it,
            ledger = ledger,
            messagesOf = { conversationId, ids -> chatMessageStream.getMessages(ids, conversationId).records },
            onDevice = ::onDevice,
            conversationOf = conversationStream::getConversationById,
            albumNameOf = ::albumNameOf,
            writer = ::writer,
        )
    }

    @OptIn(FlowPreview::class)
    fun start() {
        val copier = copier ?: return
        if (!started.compareAndSet(expect = false, update = true)) return
        scope.launch {
            for (scan in scans) guarded { copier.copy(::momentsNotDone) }
        }
        scope.launch {
            copier.setUp.filter { it }.collect { scan() }
        }
        scope.launch {
            conversationStream.conversations.map { it.dataReady }.distinctUntilChanged().filter { it }.collect { scan() }
        }
        scope.launch {
            contactRepository.isLoaded.filter { it }.collect { scan() }
        }
        scope.launch {
            eventBus.events.collect { event ->
                when {
                    event is BackendEvent.DataEvent.BatchReceived && event.driveId == chatDrive -> scan()
                    // The REST sync is silent but for this.
                    event is BackendEvent.DriveEvent.Stopped && event.driveId == chatDrive && event.totalCount > 0 -> scan()
                    // An own moment is left out while it's pending.
                    event is BackendEvent.OutboxEvent.ItemCompleted && event.driveId == chatDrive ->
                        scope.launch { if (guardedIsMoment(event.uniqueId)) scan() }
                }
            }
        }
        scan()
        scope.launch {
            combine(conversationStream.conversations.map { it.items }, contactService.names, contactRepository.isLoaded) { items, _, _ -> items }
                .debounce(RENAME_DEBOUNCE)
                .collect { items -> guarded { copier.rename(items) } }
        }
    }

    private fun scan() {
        scans.trySend(Unit)
    }

    private suspend fun momentsNotDone(): List<MessageUiModel> {
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return emptyList()
        val files = mutableListOf<HomebaseFile>()
        var cursor: QueryBatchCursor? = null
        do {
            val page = QueryBatch(identityId).queryBatchAsync(
                dbm = dbm,
                driveId = chatDrive,
                noOfItems = SCAN_PAGE,
                cursor = cursor,
                fileSystemType = 0,
                fileState = FileStateFilter.Active,
                filetypesAnyOf = listOf(ChatProtocol.MessageFileType),
                datatypesAnyOf = listOf(ChatProtocol.ChatMomentMessageDataType),
            )
            files += page.records
            cursor = page.cursor
        } while (page.hasMoreRows && page.records.isNotEmpty())
        val done = ledger.done(files.mapNotNull { it.fileMetadata.appData.uniqueId })
        return files.filter { it.fileMetadata.appData.uniqueId !in done }
            .groupBy({ it.fileMetadata.appData.groupId }, { it.fileMetadata.appData.uniqueId })
            .flatMap { (conversationId, ids) ->
                val known = ids.filterNotNull()
                if (conversationId == null || known.isEmpty()) emptyList() else chatMessageStream.getMessages(known, conversationId).records
            }
    }

    private suspend fun onDevice(ids: List<Uuid>): Set<Uuid> {
        if (ids.isEmpty()) return emptySet()
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return emptySet()
        return dbm.driveMainIndex.selectByIdentityAndDriveAndUniqueIds(identityId, chatDrive, ids).mapNotNullTo(HashSet()) { it.uniqueId }
    }

    private suspend fun guardedIsMoment(uniqueId: Uuid): Boolean {
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return false
        return try {
            dbm.driveMainIndex.selectHomebaseFileByUnique(identityId, chatDrive, uniqueId)?.fileMetadata?.appData?.dataType ==
                ChatProtocol.ChatMomentMessageDataType
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = TAG, throwable = e) { "couldn't read sent message $uniqueId" }
            false
        }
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

    // The same on every device, whatever its language: an album's name is shared, so no "You" in it.
    private fun albumNameOf(conversation: ConversationUiModel): String? {
        val self = ownerSessionRepository.user.value?.odinId ?: return null
        if (conversation.isWithSelf) return self.domainName
        if (conversation.isGroupConversation) conversation.name.takeIf { it.isNotBlank() }?.let { return it }
        // Before the contacts load, a contact would be named by its domain, then renamed.
        if (!contactRepository.isLoaded.value) return null
        val names = contactService.names.value
        return conversation.participants.filter { it != self }
            .joinToString(", ") { names[it]?.takeIf(String::isNotBlank) ?: it.domainName }
            .ifBlank { conversation.getDisplayName() }
    }

    private fun writer(source: MessageUiModel, payload: PayloadDescriptor): suspend (String) -> Boolean = { path ->
        val iv = payload.iv
        iv != null && payloadReader.writePlayable(
            PayloadLocation.Own(chatDrive, source.fileId), payload, KeyHeader(iv.bytes, source.keyHeader.aesKey), path, cache = false,
        )
    }

    private companion object {
        const val SCAN_PAGE = 100
        val RENAME_DEBOUNCE = 2.seconds
    }
}

private class DbMomentCopyLedger(private val dbm: DatabaseManager) : MomentCopyLedger {
    override suspend fun handled(momentIds: List<Uuid>): Set<Pair<Uuid, String>> =
        dbm.autoSavedMedia.savedIn(momentIds.map { it.toString() }).mapNotNullTo(HashSet()) { (momentId, key) ->
            key.removePrefix(KEY_PREFIX).takeIf { key.startsWith(KEY_PREFIX) }?.let { Uuid.parse(momentId) to it }
        }

    override suspend fun markHandled(momentId: Uuid, payloadKey: String) = dbm.autoSavedMedia.markSaved(momentId.toString(), KEY_PREFIX + payloadKey)

    override suspend fun done(momentIds: List<Uuid>): Set<Uuid> =
        dbm.autoSavedMedia.savedIn(momentIds.map { it.toString() }).mapNotNullTo(HashSet()) { (momentId, key) -> Uuid.parse(momentId).takeIf { key == DONE_KEY } }

    override suspend fun markDone(momentId: Uuid) = dbm.autoSavedMedia.markSaved(momentId.toString(), DONE_KEY)

    private companion object {
        // The shared ledger's rows for this consumer: the auto-save keys its own by file id, unprefixed.
        const val KEY_PREFIX = "moment-photos/"
        const val DONE_KEY = "moment-photos-done"
    }
}

private const val TAG = "MomentPhotoCopy"
