package id.homebase.chat.services.convo

import id.homebase.api.common.OdinId
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.textMessageHere
import id.homebase.chat.data.textPreview
import id.homebase.core.avatars.ConversationAvatarModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Locks down [mergeConversationFileUpdate] — the conversation-FILE refresh merge
 * extracted out of [ConversationStream.updateConversation].
 *
 * The regression this exists to guard against: sending a message blanked the
 * conversation's preview.
 *
 * A conversation file is mapped without a message. The pre-fix merge copied the preview fields from `incoming`
 * under an `incoming.latestMessageTimestamp >= existing.latestMessageTimestamp`
 * guard. Once `mapToBasic` started seeding `latestMessageTimestamp` from the
 * persisted localAppData sort key (commit 2e0d4e76, stamped on every send/read),
 * the post-send conv-file echo arrives with a timestamp EQUAL to `existing`, the
 * `>=` guard flips true, and the file's empty preview overwrites the real one.
 *
 * The most important test here is [postSendEcho_doesNotBlankPreview].
 */
class ConversationFileMergeTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")
    private val bob = OdinId("bob.test")
    private val convoId = Uuid.parse("11111111-1111-1111-1111-111111111111")

    /** A conversation as it lives in memory (real preview from the message pipeline). */
    private fun existing(
        lastMessage: String = "hello there",
        latestMs: Long = 10_000L,
        lastRead: Long = 0L,
        dirty: Boolean = false,
        name: String = "alice",
        isPinned: Boolean = false,
        participants: List<OdinId> = listOf(me, alice),
        state: ConversationState = ConversationState.Active,
        isGroup: Boolean = false,
        draft: String? = null,
    ) = ConversationUiModel(
        id = convoId,
        name = name,
        newestMessage = textMessageHere(lastMessage, latestMs, from = alice),
        draft = draft,
        latestMessageTimestamp = Instant.fromEpochMilliseconds(latestMs),
        unreadCount = 0,
        avatarInitials = "",
        avatarTiny = null,
        participants = participants,
        isPinned = isPinned,
        lastRead = Instant.fromEpochMilliseconds(lastRead),
        dirty = dirty,
        avatarModel = ConversationAvatarModel(
            type = ConversationAvatarModel.Type.Connection,
            odinId = alice,
        ),
        admins = emptySet(),
        conversationState = state,
        isGroup = isGroup,
    )

    /**
     * A conversation FILE refresh as produced by `mapToConversationUi(file, null)`:
     * no message, the sort timestamp comes from persisted localAppData.
     */
    private fun incomingFile(
        latestMs: Long,
        lastRead: Long = 0L,
        name: String = "alice",
        isPinned: Boolean = false,
        participants: List<OdinId> = listOf(me, alice),
        state: ConversationState = ConversationState.Active,
        isGroup: Boolean = false,
        draft: String? = null,
    ) = ConversationUiModel(
        id = convoId,
        name = name,
        draft = draft,
        latestMessageTimestamp = Instant.fromEpochMilliseconds(latestMs),
        unreadCount = 0,
        avatarInitials = "",
        avatarTiny = null,
        participants = participants,
        isPinned = isPinned,
        lastRead = Instant.fromEpochMilliseconds(lastRead),
        dirty = false,
        avatarModel = ConversationAvatarModel(
            type = ConversationAvatarModel.Type.Connection,
            odinId = alice,
        ),
        admins = emptySet(),
        conversationState = state,
        isGroup = isGroup,
    )

    /**
     * THE regression guard. After sending a message the in-memory model holds
     * the real preview ("hello there") at timestamp T; the lastRead writeback
     * echoes the conversation file back stamped at the SAME T with no
     * preview. The merge must keep the real preview.
     */
    @Test
    fun postSendEcho_doesNotBlankPreview() {
        val result = mergeConversationFileUpdate(
            existing = existing(lastMessage = "hello there", latestMs = 10_000L),
            incoming = incomingFile(latestMs = 10_000L),
        )

        assertEquals(
            "hello there",
            result.lastMessage?.text,
            "post-send conv-file echo (same timestamp, placeholder preview) must not blank lastMessage",
        )
        assertEquals(10_000L, result.latestMessageTimestamp.toEpochMilliseconds())
        assertEquals(alice, result.lastMessageFrom)
    }

    /**
     * A peer's conversation file can arrive (with its persisted sort key already
     * advanced) BEFORE the message that advanced it. The placeholder must not
     * blank the preview, and the sort timestamp must stay on `existing` so the
     * subsequent [applyIncomingMessageBump] (which requires
     * `sqlUserDate > existing.latestMessageTimestamp`) can still fire.
     */
    @Test
    fun peerFileBeforeMessage_doesNotBlankPreviewAndDoesNotAdvanceTimestamp() {
        val result = mergeConversationFileUpdate(
            existing = existing(lastMessage = "hello there", latestMs = 10_000L),
            incoming = incomingFile(latestMs = 15_000L),
        )

        assertEquals("hello there", result.lastMessage?.text)
        assertEquals(
            10_000L,
            result.latestMessageTimestamp.toEpochMilliseconds(),
            "a strictly-newer placeholder file must not advance the sort key past the message pipeline",
        )
    }

    /**
     * The draft rides the conversation file's localAppData, so the fresh file
     * owns it: a live edit or clear (locally or on another device) must overwrite
     * the stale in-memory draft, or the list row wouldn't update. #1122.
     */
    @Test
    fun draftMergesFromIncomingFile() {
        val edited = mergeConversationFileUpdate(
            existing = existing(draft = "old draft"),
            incoming = incomingFile(latestMs = 10_000L, draft = "new draft"),
        )
        assertEquals("new draft", edited.draft)

        val cleared = mergeConversationFileUpdate(
            existing = existing(draft = "old draft"),
            incoming = incomingFile(latestMs = 10_000L, draft = null),
        )
        assertEquals(null, cleared.draft, "a cleared draft on the fresh file must clear the row")
    }

    /** Structural fields still merge from the file; only the preview is frozen. */
    @Test
    fun structuralFieldsStillMergeFromFile() {
        val result = mergeConversationFileUpdate(
            existing = existing(name = "old name", isPinned = false, participants = listOf(me, alice)),
            incoming = incomingFile(
                latestMs = 10_000L,
                name = "new name",
                isPinned = true,
                participants = listOf(me, alice, bob),
            ),
        )

        assertEquals("new name", result.name)
        assertTrue(result.isPinned)
        assertEquals(listOf(me, alice, bob), result.participants)
        // ...while the preview stays from existing.
        assertEquals("hello there", result.lastMessage?.text)
    }

    /** lastRead reconciliation is preserved by the extraction. */
    @Test
    fun lastReadReconciliation_takesMaxAndClearsDirtyWhenRemoteCatchesUp() {
        val result = mergeConversationFileUpdate(
            existing = existing(lastRead = 5_000L, dirty = true),
            incoming = incomingFile(latestMs = 10_000L, lastRead = 10_000L).copy(storedPreview = textPreview("hello there", 10_000L, alice)),
        )

        assertEquals(10_000L, result.lastRead.toEpochMilliseconds())
        assertFalse(result.dirty, "dirty clears once the remote lastRead reaches our local value")
    }

    @Test
    fun leftStaysWhenAServersAnswerLacksTheTag() {
        val since = Instant.fromEpochMilliseconds(1_000L)
        fun merged(state: ConversationState, isLegacy: Boolean) = mergeConversationFileUpdate(
            existing = existing(state = ConversationState.Left, isGroup = !isLegacy).copy(isLegacyGroup = isLegacy, exitedAt = since),
            incoming = incomingFile(latestMs = 10_000L, state = state, isGroup = !isLegacy).copy(isLegacyGroup = isLegacy),
        ).let { it.conversationState to it.exitedAt }

        assertEquals(ConversationState.Left to since, merged(ConversationState.Removed, isLegacy = false))
        assertEquals(ConversationState.Left to since, merged(ConversationState.Active, isLegacy = true))
        assertEquals(ConversationState.Active to null, merged(ConversationState.Active, isLegacy = false), "rejoined on another device")
        assertEquals(ConversationState.Deleted to null, merged(ConversationState.Deleted, isLegacy = false))
        assertEquals(ConversationState.Deleted to null, merged(ConversationState.Deleted, isLegacy = true))
    }

    @Test
    fun whenWeLeftIsWhatTheFileSays() {
        val (first, second) = Instant.fromEpochMilliseconds(1_000L) to Instant.fromEpochMilliseconds(2_000L)
        fun merged(inMemory: Instant?, state: ConversationState, inFile: Instant?) = mergeConversationFileUpdate(
            existing = existing(state = ConversationState.Left, isGroup = true).copy(exitedAt = inMemory),
            incoming = incomingFile(latestMs = 10_000L, state = state, isGroup = true).copy(exitedAt = inFile),
        ).exitedAt

        assertEquals(second, merged(first, ConversationState.Left, second))
        assertEquals(second, merged(null, ConversationState.Removed, second))
        assertEquals(null, merged(first, ConversationState.RejoinPending, null))
    }

    @Test
    fun momentsSeenUpTo_takesTheLaterOfMemoryAndFile() {
        val earlier = Instant.fromEpochMilliseconds(1_000L)
        val later = Instant.fromEpochMilliseconds(2_000L)
        fun merged(inMemory: Instant?, onFile: Instant?) = mergeConversationFileUpdate(
            existing = existing().copy(momentsSeenUpTo = inMemory),
            incoming = incomingFile(latestMs = 10_000L).copy(momentsSeenUpTo = onFile),
        ).momentsSeenUpTo

        assertEquals(later, merged(earlier, later))
        assertEquals(later, merged(later, earlier))
        assertEquals(earlier, merged(null, earlier))
        assertEquals(earlier, merged(earlier, null))
    }

    @Test
    fun momentsSeenUpTo_reloadKeepsTheLater() {
        val earlier = Instant.fromEpochMilliseconds(1_000L)
        val later = Instant.fromEpochMilliseconds(2_000L)
        val disk = incomingFile(latestMs = 10_000L).copy(momentsSeenUpTo = earlier)
        val prior = existing().copy(momentsSeenUpTo = later)
        assertEquals(later, mergeReloadedConversationRow(disk, prior).merged.momentsSeenUpTo)
        assertEquals(later, mergeReloadedConversationRow(disk.copy(momentsSeenUpTo = later), prior.copy(momentsSeenUpTo = null)).merged.momentsSeenUpTo)
    }
}
