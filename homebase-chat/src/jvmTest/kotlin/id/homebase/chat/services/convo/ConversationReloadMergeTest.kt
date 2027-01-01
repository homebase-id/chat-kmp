package id.homebase.chat.services.convo

import id.homebase.api.common.OdinId
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.textMessageHere
import id.homebase.core.avatars.ConversationAvatarModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Locks down [mergeReloadedConversationRow] — the per-row reconcile of
 * [ConversationStream.loadBasicConversations], which replaces the whole in-memory list
 * with freshly mapped disk rows on every chat-drive `DriveEvent.Stopped(totalCount > 0)`.
 *
 * The regression this exists to guard against: on app open the reload wiped every resolved
 * snippet, so populated rows rendered the
 * "No messages yet" fallback until `enrichWithLastMessages` re-ran its JOIN — measured at
 * 115-452ms on a Redmi Note 5 Pro.
 *
 * The most important test here is [reloadKeepsResolvedPreview].
 */
class ConversationReloadMergeTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")
    private val convoId = Uuid.parse("11111111-1111-1111-1111-111111111111")

    /** A row as it lives in memory once the message pipeline has enriched it. */
    private fun enrichedInMemory(
        lastMessage: String = "hello there",
        latestMs: Long = 10_000L,
        lastRead: Long = 0L,
        dirty: Boolean = false,
        unreadCount: Int = 3,
        state: ConversationState = ConversationState.Active,
    ) = ConversationUiModel(
        id = convoId,
        name = "alice",
        newestMessage = textMessageHere(lastMessage, latestMs, from = alice, deliveryStatus = 40),
        latestMessageTimestamp = Instant.fromEpochMilliseconds(latestMs),
        unreadCount = unreadCount,
        avatarInitials = "",
        avatarTiny = null,
        participants = listOf(me, alice),
        lastRead = Instant.fromEpochMilliseconds(lastRead),
        dirty = dirty,
        avatarModel = ConversationAvatarModel(
            type = ConversationAvatarModel.Type.Connection,
            odinId = alice,
        ),
        admins = emptySet(),
        conversationState = state,
    )

    /**
     * A row straight out of `ConversationMapper.mapToBasic` — the shape
     * `loadBasicConversations` produces. No message: the mapper does one
     * plain SELECT. `unreadCount` is always 0 (the disk row cannot know it).
     */
    private fun diskBasic(
        latestMs: Long = 10_000L,
        lastRead: Long = 0L,
        state: ConversationState = ConversationState.Active,
    ) = ConversationUiModel(
        id = convoId,
        name = "alice",
        latestMessageTimestamp = Instant.fromEpochMilliseconds(latestMs),
        unreadCount = 0,
        avatarInitials = "",
        avatarTiny = null,
        participants = listOf(me, alice),
        lastRead = Instant.fromEpochMilliseconds(lastRead),
        dirty = false,
        avatarModel = ConversationAvatarModel(
            type = ConversationAvatarModel.Type.Connection,
            odinId = alice,
        ),
        admins = emptySet(),
        conversationState = state,
    )

    /**
     * THE regression guard. A post-sync reload maps the conversation file again and gets
     * no message with it. The reconcile must keep the preview the message pipeline
     * resolved, or the row renders "No messages yet" for the width of the enrich JOIN.
     */
    @Test
    fun reloadKeepsResolvedPreview() {
        val result = mergeReloadedConversationRow(
            disk = diskBasic(),
            prior = enrichedInMemory(lastMessage = "hello there"),
        )

        assertEquals("hello there", result.merged.lastMessage?.text)
        assertFalse(result.merged.isKnownEmpty, "that is the 'No messages yet' flash")
        assertEquals(40, result.merged.lastMessageHere?.deliveryStatus)
        assertEquals(alice, result.merged.lastMessageFrom)
    }

    @Test
    fun reloadKeepsUnreadCountAndLocalReadState() {
        val result = mergeReloadedConversationRow(
            disk = diskBasic(lastRead = 0L),
            prior = enrichedInMemory(unreadCount = 3, lastRead = 5_000L, dirty = true),
        )

        assertEquals(3, result.merged.unreadCount)
        assertEquals(Instant.fromEpochMilliseconds(5_000L), result.merged.lastRead)
        assertTrue(result.merged.dirty, "an un-flushed lastRead advance still owes a push")
        assertFalse(result.remoteLastReadAdvanced)
    }

    /** A peer device's read echo arrives on disk ahead of ours: adopt it and report it. */
    @Test
    fun remoteReadAdvanceIsAdoptedAndReported() {
        val result = mergeReloadedConversationRow(
            disk = diskBasic(lastRead = 9_000L),
            prior = enrichedInMemory(lastRead = 5_000L, dirty = true),
        )

        assertEquals(Instant.fromEpochMilliseconds(9_000L), result.merged.lastRead)
        assertFalse(result.merged.dirty, "the remote read caught up with ours; nothing to push")
        assertTrue(result.remoteLastReadAdvanced)
    }

    /** The sort key never regresses behind what the message pipeline resolved. */
    @Test
    fun sortKeyNeverRegresses() {
        val result = mergeReloadedConversationRow(
            disk = diskBasic(latestMs = 8_000L),
            prior = enrichedInMemory(latestMs = 10_000L),
        )

        assertEquals(Instant.fromEpochMilliseconds(10_000L), result.merged.latestMessageTimestamp)
    }

    @Test
    fun newerDiskSortKeyWins() {
        val result = mergeReloadedConversationRow(
            disk = diskBasic(latestMs = 12_000L),
            prior = enrichedInMemory(latestMs = 10_000L),
        )

        assertEquals(Instant.fromEpochMilliseconds(12_000L), result.merged.latestMessageTimestamp)
    }

    /** Cold start: no prior row to carry anything from, the disk row stands as mapped. */
    @Test
    fun coldStartPassesTheDiskRowThrough() {
        val disk = diskBasic()
        val result = mergeReloadedConversationRow(disk = disk, prior = null)

        assertEquals(disk, result.merged)
        assertFalse(result.remoteLastReadAdvanced)
    }

    /**
     * A conversation that became a Deleted placeholder is not the same thread any more,
     * and no enrich pass will correct a carried-over preview — so it carries none.
     */
    @Test
    fun deletedPlaceholderCarriesNoPreview() {
        val result = mergeReloadedConversationRow(
            disk = diskBasic(state = ConversationState.Deleted),
            prior = enrichedInMemory(lastMessage = "hello there").copy(unreadCount = 3),
        )

        assertNull(result.merged.lastMessage)
        assertEquals(0, result.merged.unreadCount)
    }

    @Test
    fun invalidPlaceholderCarriesNoPreview() {
        val result = mergeReloadedConversationRow(
            disk = diskBasic(state = ConversationState.Invalid),
            prior = enrichedInMemory(lastMessage = "hello there"),
        )

        assertNull(result.merged.lastMessage)
    }

    // The reload reads the list when it writes, so a notification's cold Mark as read that
    // inserts and advances a row while the conversation query runs is not dropped.
    @Test
    fun readAdvancedDuringTheQuerySurvivesTheReload() {
        val disk = listOf(diskBasic(latestMs = 5_000L, lastRead = 1_000L))
        val listAtWrite = listOf(
            diskBasic(latestMs = 5_000L, lastRead = 1_000L).advancedLastRead(Instant.fromEpochMilliseconds(5_000L)),
        )

        val row = reloadedRows(listAtWrite, disk).items.single()

        assertEquals(5_000L, row.lastRead.toEpochMilliseconds())
        assertTrue(row.dirty)
    }

    @Test
    fun reloadKeepsLeftSticky() {
        val row = reloadedRows(
            current = listOf(enrichedInMemory(state = ConversationState.Left)),
            disk = listOf(diskBasic(state = ConversationState.Removed)),
        ).items.single()

        assertEquals(ConversationState.Left, row.conversationState)
    }

    @Test
    fun reloadTakesWhenWeLeftFromTheFile() {
        val left = enrichedInMemory(state = ConversationState.Left).copy(exitedAt = Instant.fromEpochMilliseconds(1_000))
        val disk = diskBasic(state = ConversationState.Left).copy(exitedAt = Instant.fromEpochMilliseconds(2_000))
        assertEquals(disk.exitedAt, reloadedRows(listOf(left), listOf(disk)).items.single().exitedAt)
    }

    @Test
    fun reloadShowsThatWeWereAddedAgain() {
        val left = enrichedInMemory(state = ConversationState.Left).copy(exitedAt = Instant.fromEpochMilliseconds(1_000))
        val row = reloadedRows(listOf(left), listOf(diskBasic(state = ConversationState.RejoinPending))).items.single()
        assertEquals(ConversationState.RejoinPending, row.conversationState)
        assertNull(row.exitedAt)
    }

    @Test
    fun aLastMessageLoadedBeforeWeLeftDoesNotReplaceTheOneShownSince() {
        val before = listOf(enrichedInMemory(lastMessage = "earlier", latestMs = 5_000))
        val loaded = listOf(enrichedInMemory(lastMessage = "after", latestMs = 20_000))
        val now = before.map { it.copy(exitedAt = Instant.fromEpochMilliseconds(10_000)) }
        assertEquals("earlier", withLoadedLastMessages(now, before, loaded).single().lastMessage?.text)
    }

    @Test
    fun insertingAListedIdKeepsOneRow() {
        val data = ConversationsData(items = listOf(enrichedInMemory()))

        assertEquals(1, data.withInserted(diskBasic()).items.size)
        assertEquals(data, data.withInserted(diskBasic()))
    }

    @Test
    fun aRowPutAwayOrBackAgainStaysOverAnOlderFile() {
        fun at(ms: Long, state: ConversationState) = diskBasic(state = state).copy(fileUpdated = Instant.fromEpochMilliseconds(ms))
        val away = listOf(ConversationState.Deleted, ConversationState.Archived)
        for ((now, before) in away.flatMap { listOf(it to ConversationState.Active, ConversationState.Active to it) }) {
            fun afterReloadWith(disk: ConversationUiModel) = reloadedRows(listOf(at(20, now)), listOf(disk)).items.single().conversationState
            assertEquals(now, afterReloadWith(at(10, before)))
            assertEquals(before, afterReloadWith(at(21, before)))
        }
    }
}
