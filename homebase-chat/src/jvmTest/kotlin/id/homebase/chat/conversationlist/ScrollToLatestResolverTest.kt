package id.homebase.chat.conversationlist

import id.homebase.api.client.KeyHeader
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.MessageAppData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Covers [resolveScrollToLatestPosition], the bottom-anchor producer behind the
 * scroll-to-bottom FAB's "deep in history" branch.
 *
 * Bug: when the user was paged backwards far enough that the window trimmed
 * (`hasNewerMessages == true`), tapping the FAB reloaded the latest page but
 * never scrolled — the listState stayed parked at its stale history index and
 * the user landed mid-window. The fix has the VM mark the reload and resolve a
 * `triggerScroll` anchor on the next emission; these tests lock that the
 * anchor is the list's end (and that it degrades to null when there is nothing
 * to land on).
 */
class ScrollToLatestResolverTest {

    private val alice = OdinId("alice.test")
    private val baseTime = Instant.fromEpochMilliseconds(1_700_000_000_000L)

    private fun message(id: Uuid = Uuid.random()): MessageListContentModel.Message =
        MessageListContentModel.Message(
            message = MessageUiModel(
                id = id,
                globalTransitId = null,
                fileId = Uuid.random(),
                conversationId = Uuid.random(),
                content = "test",
                userDate = baseTime,
                modified = null,
                created = baseTime,
                originalAuthor = alice,
                sender = alice,
                displayName = alice.domainName,
                localReadTimestamp = null,
                isDeleted = false,
                isPendingSend = false,
                versionTag = Uuid.NIL,
                messageAppData = MessageAppData(),
                reactionPreview = null,
                previewThumbnail = null,
                payloads = null,
                keyHeader = KeyHeader.empty(),
                hasMore = false,
            ),
        )

    @Test
    fun deepHistoryReload_landsAtTheListEnd() {
        val models = listOf<MessageListContentModel>(
            MessageListContentModel.LoadingOlder,
            MessageListContentModel.Section(date = kotlinx.datetime.LocalDate(2026, 1, 1)),
            message(),
            message(),
        )

        val pos = resolveScrollToLatestPosition(models)

        assertNotNull(pos)
        assertEquals(Int.MAX_VALUE, pos.firstVisibleItemIndex)
        assertTrue(pos.triggerScroll)
    }

    @Test
    fun noMessageRows_returnsNull() {
        val models = listOf<MessageListContentModel>(
            MessageListContentModel.Header,
            MessageListContentModel.UnreadSeparator,
        )
        assertNull(resolveScrollToLatestPosition(models))
    }

    @Test
    fun emptyList_returnsNull() {
        assertNull(resolveScrollToLatestPosition(emptyList()))
    }
}
