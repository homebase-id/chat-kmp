package id.homebase.chat.services

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.drives.query.TimeRowCursor
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.database.CursorStorage
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.core.config.chatTargetDrive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

/**
 * Server-side backfill for chats whose older messages aren't on this device: the fresh sync doesn't bring them all, see
 * [id.homebase.api.sync.DriveSyncPolicy.FreshStart]. Pages are upserted locally with cursor = null, so the drive's incremental
 * sync cursor is never touched, and how far a chat is filled is saved with them, see [ChatFilledFrom].
 */
class ChatServerHistory(
    private val credentialsManager: CredentialsManager,
    private val dbm: DatabaseManager,
    private val driveQueryProvider: DriveQueryProvider,
    private val onStatusMessages: suspend (conversationId: Uuid) -> Unit = {},
) {
    private val chatDrive = chatTargetDrive.alias
    private val fileProcessor = MainIndexMetaHelpers.HomebaseFileProcessor(dbm)
    private val loads = mutableMapOf<Uuid, Mutex>()
    private val loadsLock = Mutex()

    suspend fun filledFrom(conversationId: Uuid): TimeRowCursor? = ChatFilledFrom.of(dbm, conversationId)

    /**
     * Fetch a page of [PAGE_SIZE] messages older than what the chat is filled from, and upsert them into the local index; the
     * first time as many as it takes to get past that, see [ChatFilledFrom.askFrom]. On a device that synced before that was
     * kept, older than [oldestLocalSqlUserDateMs]; on one that never finished a sync, and with no message here, the newest.
     * Overlap at a tied userDate boundary is expected and harmless — the modified-timestamp guard in the upsert rejects rows
     * we already have. Network failures propagate; the caller resets its loading state and says so. Runs on
     * Default: the chat screen calls it on Main, and decoding a page would hold Main.
     *
     * @return where it asked from: what it brought is older than that. Null for the newest there are.
     */
    suspend fun fetchOlderPage(conversationId: Uuid, oldestLocalSqlUserDateMs: Long? = null): TimeRowCursor? = oneLoadAtATime(conversationId) {
        val filledFrom = filledFrom(conversationId)
        val from = askFrom(conversationId) { oldestLocalSqlUserDateMs }
        var reached = fetch(conversationId, from, PAGE_SIZE)
        while (filledFrom != null && reached >= filledFrom && reached != CHAT_START) reached = fetch(conversationId, reached, PAGE_SIZE)
        from
    }

    // Two side by side, such as a jump and scrolling up, would ask for the same messages.
    private suspend fun <T> oneLoadAtATime(conversationId: Uuid, load: suspend () -> T): T = withContext(Dispatchers.Default) {
        loadsLock.withLock { loads.getOrPut(conversationId) { Mutex() } }.withLock { load() }
    }

    // Before a sync has finished what is here came by itself, and others may be missing around it.
    private suspend fun askFrom(conversationId: Uuid, oldestHere: suspend () -> Long?): TimeRowCursor? =
        ChatFilledFrom.askFrom(dbm, conversationId)
            ?: if (CursorStorage(dbm, chatDrive).hasCursor()) oldestHere()?.let { TimeRowCursor(UnixTimeUtc(it)) } else null

    /**
     * Fetch what lies between [sentAtMs] and where [fetchOlderPage] would ask from. What arrived before one of its requests
     * failed stays. On a device that synced before that was kept, the oldest message is the one [oldestSentAfter] that: one
     * older still came by itself, and has a gap after it.
     *
     * @return false when there was nothing to fetch.
     */
    suspend fun fillDownTo(conversationId: Uuid, sentAtMs: Long, oldestSentAfter: suspend () -> Long?): Boolean = oneLoadAtATime(conversationId) {
        val to = TimeRowCursor.startOf(UnixTimeUtc(sentAtMs))
        val from = askFrom(conversationId, oldestSentAfter)
        if (from != null && from <= to) return@oneLoadAtATime false
        fill(conversationId, from, to)
        true
    }

    private suspend fun fill(conversationId: Uuid, from: TimeRowCursor?, to: TimeRowCursor): TimeRowCursor {
        var reached = fetch(conversationId, from, JUMP_PAGE_SIZE, to)
        while (reached > to) reached = fetch(conversationId, reached, JUMP_PAGE_SIZE, to)
        return reached
    }

    /** The messages before [from], newest first: at most [count], and none from before [to]. Returns how far down the chat is filled. */
    private suspend fun fetch(conversationId: Uuid, from: TimeRowCursor?, count: Int, to: TimeRowCursor? = null): TimeRowCursor {
        val creds = credentialsManager.requireActiveCredentials()
        val askedAt = UnixTimeUtc.now()
        val response = ask(conversationId, from, count, to)
        val reached = if (response.hasMoreRows) checkNotNull(response.cursor()?.paging) else to ?: CHAT_START
        val upserted = savePage(conversationId, creds.getIdentityId(), response.searchResults, from, reached, askedAt)
        Logger.i(tag = "ChatPaging") {
            "fetch($conversationId) from=$from to=$to fetched=${response.searchResults.size} upserted=$upserted reached=$reached"
        }
        // Most likely the whole chat was deleted, and then page after page would bring nothing that shows.
        if (to != null || !response.hasMoreRows || response.searchResults.lastOrNull()?.isSoftDeleted() != true) return reached
        val older = ask(conversationId, reached, count = 1, onlyActive = true).searchResults.firstOrNull()
        if (older != null) return fill(conversationId, reached, TimeRowCursor.startOf(UnixTimeUtc(older.sqlUserDateMs())))
        dbm.withWriteTransaction { ChatFilledFrom.moveDown(it, conversationId, reached, CHAT_START, askedAt) }
        return CHAT_START
    }

    private suspend fun ask(
        conversationId: Uuid,
        from: TimeRowCursor?,
        count: Int,
        to: TimeRowCursor? = null,
        onlyActive: Boolean = false,
    ) = driveQueryProvider.queryBatch(
        chatDrive,
        QueryBatchRequest(
            queryParams = FileQueryParams(
                fileType = listOf(ChatProtocol.MessageFileType),
                fileState = listOf(FileState.Active).takeIf { onlyActive },
                archivalStatus = listOf(ArchivalStatus.None.value, ArchivalStatus.Archived.value).takeIf { onlyActive },
                groupId = listOf(conversationId),
            ),
            resultOptionsRequest = QueryBatchResultOptionsRequest(
                cursorState = QueryBatchCursor(paging = from, stop = to).takeIf { it != QueryBatchCursor() }?.toJson(),
                maxRecords = count,
                includeMetadataHeader = true,
                includeTransferHistory = true,
                ordering = QueryBatchSortOrder.NewestFirst,
                sorting = QueryBatchSortField.UserDate,
            ),
        ),
    )

    // Leaving the screen can't come in between: a page that's saved isn't fetched again.
    private suspend fun savePage(
        conversationId: Uuid,
        identityId: Uuid,
        files: List<HomebaseFile>,
        from: TimeRowCursor?,
        reached: TimeRowCursor,
        askedAt: UnixTimeUtc,
    ): Int = withContext(NonCancellable) {
        val upserted = fileProcessor.baseUpsertEntryZapZap(identityId, chatDrive, fileHeaders = files, cursor = null) { db ->
            ChatFilledFrom.moveDown(db, conversationId, from, reached, askedAt)
        }.size
        if (files.any { it.fileMetadata.appData.dataType == ChatProtocol.ChatStatusMessageDataType }) {
            try {
                onStatusMessages(conversationId)
            } catch (e: Exception) {
                Logger.e(tag = "ChatPaging", throwable = e) { "status messages of an older page of $conversationId failed" }
            }
        }
        upserted
    }

    companion object {
        const val PAGE_SIZE = PaginatedConversationState.PAGE_SIZE
        const val JUMP_PAGE_SIZE = 1000
    }
}
