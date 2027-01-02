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

    private fun reloaded(disk: ConversationUiModel, prior: ConversationUiModel, was: ConversationUiModel = prior) =
        mergeReloadedConversationRow(was, prior, disk)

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
        val result = reloaded(
            disk = diskBasic(),
            prior = enrichedInMemory(lastMessage = "hello there"),
        )

        assertEquals("hello there", result.lastMessage?.text)
        assertFalse(result.isKnownEmpty, "that is the 'No messages yet' flash")
        assertEquals(40, result.lastMessageHere?.deliveryStatus)
        assertEquals(alice, result.lastMessageFrom)
    }

    @Test
    fun reloadKeepsUnreadCountAndLocalReadState() {
        val result = reloaded(
            disk = diskBasic(lastRead = 0L),
            prior = enrichedInMemory(unreadCount = 3, lastRead = 5_000L, dirty = true),
        )

        assertEquals(3, result.unreadCount)
        assertEquals(Instant.fromEpochMilliseconds(5_000L), result.lastRead)
        assertTrue(result.dirty, "an un-flushed lastRead advance still owes a push")
    }

    /** A peer device's read echo arrives on disk ahead of ours: adopt it. */
    @Test
    fun remoteReadAdvanceIsAdopted() {
        val result = reloaded(
            disk = diskBasic(lastRead = 9_000L),
            prior = enrichedInMemory(lastRead = 5_000L, dirty = true),
        )

        assertEquals(Instant.fromEpochMilliseconds(9_000L), result.lastRead)
        assertFalse(result.dirty, "the remote read caught up with ours; nothing to push")
    }

    /** The sort key never regresses behind what the message pipeline resolved. */
    @Test
    fun sortKeyNeverRegresses() {
        val result = reloaded(
            disk = diskBasic(latestMs = 8_000L),
            prior = enrichedInMemory(latestMs = 10_000L),
        )

        assertEquals(Instant.fromEpochMilliseconds(10_000L), result.latestMessageTimestamp)
    }

    @Test
    fun newerDiskSortKeyWins() {
        val result = reloaded(
            disk = diskBasic(latestMs = 12_000L),
            prior = enrichedInMemory(latestMs = 10_000L),
        )

        assertEquals(Instant.fromEpochMilliseconds(12_000L), result.latestMessageTimestamp)
    }

    /**
     * A conversation that became a Deleted placeholder is not the same thread any more,
     * and no enrich pass will correct a carried-over preview — so it carries none.
     */
    @Test
    fun deletedPlaceholderCarriesNoPreview() {
        val result = reloaded(
            disk = diskBasic(state = ConversationState.Deleted),
            prior = enrichedInMemory(lastMessage = "hello there"),
        )

        assertNull(result.lastMessage)
    }

    @Test
    fun invalidPlaceholderCarriesNoPreview() {
        val result = reloaded(
            disk = diskBasic(state = ConversationState.Invalid),
            prior = enrichedInMemory(lastMessage = "hello there"),
        )

        assertNull(result.lastMessage)
    }

    @Test
    fun readAdvancedDuringTheQuerySurvivesTheReload() {
        val disk = diskBasic(latestMs = 5_000L, lastRead = 1_000L)

        val row = reloaded(disk, prior = disk.advancedLastRead(Instant.fromEpochMilliseconds(5_000L)))

        assertEquals(5_000L, row.lastRead.toEpochMilliseconds())
        assertTrue(row.dirty)
    }

    @Test
    fun reloadKeepsLeftSticky() {
        val row = reloaded(
            prior = enrichedInMemory(state = ConversationState.Left),
            disk = diskBasic(state = ConversationState.Removed),
        )

        assertEquals(ConversationState.Left, row.conversationState)
    }

    @Test
    fun reloadTakesWhenWeLeftFromTheFile() {
        val left = enrichedInMemory(state = ConversationState.Left).copy(exitedAt = Instant.fromEpochMilliseconds(1_000))
        val disk = diskBasic(state = ConversationState.Left).copy(exitedAt = Instant.fromEpochMilliseconds(2_000))
        assertEquals(disk.exitedAt, reloaded(disk, left).exitedAt)
    }

    @Test
    fun reloadShowsThatWeWereAddedAgain() {
        val left = enrichedInMemory(state = ConversationState.Left).copy(exitedAt = Instant.fromEpochMilliseconds(1_000))
        val row = reloaded(diskBasic(state = ConversationState.RejoinPending), left)
        assertEquals(ConversationState.RejoinPending, row.conversationState)
        assertNull(row.exitedAt)
    }

    @Test
    fun aLastMessageLoadedBeforeWeLeftDoesNotReplaceTheOneShownSince() {
        val before = enrichedInMemory(lastMessage = "earlier", latestMs = 5_000)
        val loaded = enrichedInMemory(lastMessage = "after", latestMs = 20_000)
        val now = before.copy(exitedAt = Instant.fromEpochMilliseconds(10_000))
        assertEquals("earlier", withLoadedLastMessage(before, now, loaded).lastMessage?.text)
    }

    @Test
    fun insertingAListedIdKeepsOneRow() {
        val data = ConversationsData(items = listOf(enrichedInMemory()))

        assertEquals(1, data.withInserted(diskBasic()).items.size)
        assertEquals(data, data.withInserted(diskBasic()))
    }

    @Test
    fun anOlderFileReadByAReloadNeverReplacesTheRow() {
        val now = enrichedInMemory().copy(fileUpdated = Instant.fromEpochMilliseconds(20), isPinned = true, draft = "typed")
        val older = diskBasic().copy(fileUpdated = Instant.fromEpochMilliseconds(10))
        assertEquals(now, reloaded(older, now, was = now.copy(isPinned = false)))
        assertFalse(reloaded(older.copy(fileUpdated = Instant.fromEpochMilliseconds(21)), now, was = now.copy(isPinned = false)).isPinned)
    }

    @Test
    fun aRowPutAwayOrBackAgainStaysOverAnOlderFile() {
        fun at(ms: Long, state: ConversationState) = diskBasic(state = state).copy(fileUpdated = Instant.fromEpochMilliseconds(ms))
        val away = listOf(ConversationState.Deleted, ConversationState.Archived)
        for ((now, before) in away.flatMap { listOf(it to ConversationState.Active, ConversationState.Active to it) }) {
            fun statesWith(file: ConversationUiModel, was: ConversationUiModel = at(10, before)) = at(20, now).let {
                setOf(reloaded(disk = file, prior = it, was), mergeConversationFileUpdate(existing = it, incoming = file))
            }.map { it.conversationState }.toSet()
            assertEquals(setOf(now), statesWith(at(10, before)))
            assertEquals(setOf(before), statesWith(at(21, before)))
            assertEquals(setOf(before), statesWith(at(10, before).copy(isOnlyOnDevice = true), was = at(20, now)), "one only on this device")
        }
    }
}
