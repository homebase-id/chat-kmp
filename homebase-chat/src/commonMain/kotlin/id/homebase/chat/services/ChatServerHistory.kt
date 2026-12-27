package id.homebase.chat.services

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResultOptionsRequest
import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.FileQueryParams
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.drives.query.TimeRowCursor
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.core.config.chatTargetDrive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

/**
 * Server-side backfill for chats whose older messages aren't on this device (#1223): the fresh sync doesn't bring them all, see
 * [id.homebase.api.sync.DriveSyncPolicy.FreshStart]. Pages are upserted locally with cursor = null, so the drive's incremental
 * sync cursor is never touched, and how far a chat is filled is saved with them, see [ChatFilledFrom].
 */
class ChatServerHistory(
    private val credentialsManager: CredentialsManager,
    private val dbm: DatabaseManager,
    private val driveQueryProvider: DriveQueryProvider,
    private val onStatusMessages: suspend (conversationId: Uuid) -> Unit = {},
) {
    data class OlderPage(val upsertedCount: Int, val filledFrom: TimeRowCursor)

    private val chatDrive = chatTargetDrive.alias
    private val fileProcessor = MainIndexMetaHelpers.HomebaseFileProcessor(dbm)

    suspend fun filledFrom(conversationId: Uuid): TimeRowCursor? = ChatFilledFrom.of(dbm, conversationId)

    /**
     * Fetch up to [PAGE_SIZE] messages older than what the chat is filled from, and upsert them into the local index. On a
     * device that doesn't know that, older than [oldestLocalSqlUserDateMs] (null = empty local window → newest server page).
     * Overlap at a tied userDate boundary is expected and harmless — the modified-timestamp guard in the upsert rejects rows
     * we already have. Network failures propagate; the caller resets its loading state and offers to try again. Runs on
     * Default: the chat screen calls it on Main, and decoding a page would hold Main.
     */
    suspend fun fetchOlderPage(conversationId: Uuid, oldestLocalSqlUserDateMs: Long?): OlderPage = withContext(Dispatchers.Default) {
        val from = filledFrom(conversationId) ?: oldestLocalSqlUserDateMs?.let { TimeRowCursor(UnixTimeUtc(it)) }
        fetch(conversationId, from, PAGE_SIZE)
    }

    /** Fetch what lies between [sentAtMs] and what the chat is filled from. What arrived before one of its requests failed stays. */
    suspend fun fillDownTo(conversationId: Uuid, sentAtMs: Long): Unit = withContext(Dispatchers.Default) {
        val to = TimeRowCursor(UnixTimeUtc(sentAtMs), row = 0L)
        var from = filledFrom(conversationId) ?: return@withContext
        while (from > to) from = fetch(conversationId, from, JUMP_PAGE_SIZE, to).filledFrom
    }

    /** The messages before [from], newest first: at most [count], and none from before [to], which is then what the chat is filled from. */
    private suspend fun fetch(conversationId: Uuid, from: TimeRowCursor?, count: Int, to: TimeRowCursor = CHAT_START): OlderPage {
        val creds = credentialsManager.requireActiveCredentials()
        val request = QueryBatchRequest(
            queryParams = FileQueryParams(
                fileType = listOf(ChatProtocol.MessageFileType),
                groupId = listOf(conversationId),
            ),
            resultOptionsRequest = QueryBatchResultOptionsRequest(
                cursorState = QueryBatchCursor(paging = from, stop = to.takeIf { it != CHAT_START })
                    .takeIf { it != QueryBatchCursor() }?.toJson(),
                maxRecords = count,
                includeMetadataHeader = true,
                includeTransferHistory = true,
                ordering = QueryBatchSortOrder.NewestFirst,
                sorting = QueryBatchSortField.UserDate,
            ),
        )
        val response = driveQueryProvider.queryBatch(chatDrive, request)
        val files = response.searchResults
        val filledFrom = if (!response.hasMoreRows) to else {
            response.cursorState?.let(QueryBatchCursor::fromJson)?.paging ?: TimeRowCursor(UnixTimeUtc(files.minOf { it.sqlUserDateMs() }))
        }
        val upserted = savePage(conversationId, creds.getIdentityId(), files, from, filledFrom)
        Logger.i(tag = "ChatPaging") {
            "fetch($conversationId) from=$from to=$to fetched=${files.size} upserted=$upserted filledFrom=$filledFrom"
        }
        return OlderPage(upsertedCount = upserted, filledFrom = filledFrom)
    }

    // Leaving the screen can't come in between: a page that's saved isn't fetched again.
    private suspend fun savePage(
        conversationId: Uuid,
        identityId: Uuid,
        files: List<HomebaseFile>,
        from: TimeRowCursor?,
        filledFrom: TimeRowCursor,
    ): Int = withContext(NonCancellable) {
        val upserted = fileProcessor.baseUpsertEntryZapZap(identityId, chatDrive, fileHeaders = files, cursor = null) { db ->
            ChatFilledFrom.moveDown(db, conversationId, from, filledFrom)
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
