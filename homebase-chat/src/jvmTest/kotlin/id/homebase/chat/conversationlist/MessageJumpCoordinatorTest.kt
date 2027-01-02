package id.homebase.chat.conversationlist

import id.homebase.api.client.KeyHeader
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.AroundMessage
import id.homebase.chat.services.MessageAppData
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * A pinned-bar tap / reply-quote tap on a message that has scrolled out of the
 * in-memory window used to fall through an `indexOfLast == -1` and do nothing.
 */
class MessageJumpCoordinatorTest {

    private val conversationId = Uuid.random()
    private val alice = OdinId("alice.test")
    private val baseTime = Instant.fromEpochMilliseconds(1_700_000_000_000L)

    private fun message(id: Uuid): MessageListContentModel.Message =
        MessageListContentModel.Message(
            message = MessageUiModel(
                id = id,
                globalTransitId = null,
                fileId = Uuid.random(),
                conversationId = conversationId,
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
            )
        )

    private inner class Harness(
        windowIds: List<Uuid>,
        private val onDisk: Set<Uuid> = windowIds.toSet(),
        private val excludedFromView: Set<Uuid> = emptySet(),
    ) {
        val window = windowIds.toMutableList()
        val shownFromHere = mutableListOf<Uuid>()
        val fetched = mutableListOf<Uuid>()
        val awaited = mutableListOf<Uuid>()
        var fetch: suspend (Uuid) -> AroundMessage = { AroundMessage.NotHere }
        var arrives: suspend (Uuid) -> Boolean = { false }
        val reported = mutableListOf<Pair<Uuid, Any>>()

        fun coordinator(scope: CoroutineScope, state: MutableStateFlow<MessageListUiState>) = MessageJumpCoordinator(
            scope = scope,
            messagesUiState = state,
            isMessageInWindow = { _, messageId -> window.contains(messageId) },
            isMessageShown = { _, messageId -> window.contains(messageId) },
            isExcludedFromView = { _, messageId ->
                window.contains(messageId) && excludedFromView.contains(messageId)
            },
            showFromHere = { _, messageId ->
                shownFromHere += messageId
                onDisk.contains(messageId).also { if (it) window += messageId }
            },
            fetch = { _, messageId ->
                fetched += messageId
                fetch(messageId).also { if (it == AroundMessage.Shown) window += messageId }
            },
            awaitArrival = { _, messageId -> awaited += messageId; arrives(messageId) },
            reportNotShown = { _, messageId, outcome -> reported += messageId to outcome },
            reportExcluded = { _, messageId -> reported += messageId to "excluded" },
            reportFailed = { _, messageId, cause -> reported += messageId to cause },
        )
    }

    private fun assertAtRest(state: MessageListUiState, coordinator: MessageJumpCoordinator) {
        assertNull(coordinator.pendingTarget)
        assertNull(state.highlightedMessageId)
        assertNull(state.awaitingJumpMessageId)
    }

    private fun stateWith(items: List<MessageListContentModel>) =
        MutableStateFlow(MessageListUiState(messages = items.toPersistentList()))

    @Test
    fun inWindowTarget_scrollsAndHighlightsWithoutLoading() = runTest {
        val target = Uuid.random()
        val items = listOf(message(Uuid.random()), message(target), message(Uuid.random()))
        val state = stateWith(items)
        val harness = Harness(windowIds = items.map { it.message.id })
        val coordinator = harness.coordinator(this, state)

        coordinator.jumpTo(conversationId, target)
        runCurrent()

        assertTrue(harness.shownFromHere.isEmpty() && harness.fetched.isEmpty())
        val scroll = assertNotNull(state.value.scrollPosition)
        assertEquals(1, scroll.firstVisibleItemIndex)
        assertTrue(scroll.triggerScroll)
        assertEquals(target, state.value.highlightedMessageId)
        assertNull(coordinator.pendingTarget)
    }

    @Test
    fun aTargetStillDrawnFromAWindowThatIsGone_isLoadedNotScrolledTo() = runTest {
        val target = Uuid.random()
        val state = stateWith(listOf(message(target)))
        val harness = Harness(windowIds = emptyList(), onDisk = setOf(target))

        harness.coordinator(this, state).jumpTo(conversationId, target)
        runCurrent()

        assertNull(state.value.scrollPosition)
        assertEquals(listOf(target), harness.shownFromHere)
    }

    @Test
    fun outOfWindowTarget_isShownFromHereThenResolvesOnNextEmission() = runTest {
        val target = Uuid.random()
        val state = stateWith(listOf(message(Uuid.random())))
        val harness = Harness(windowIds = emptyList(), onDisk = setOf(target))
        val coordinator = harness.coordinator(this, state)

        coordinator.jumpTo(conversationId, target)
        runCurrent()

        assertEquals(listOf(target), harness.shownFromHere)
        assertEquals(emptyList(), harness.fetched)
        assertNull(state.value.scrollPosition)
        assertEquals(target, state.value.highlightedMessageId)
        assertNull(state.value.awaitingJumpMessageId)

        assertEquals(JumpTargetResolution.Pending, coordinator.resolvePendingJump(listOf(message(Uuid.random()))))
        assertEquals(target, coordinator.pendingTarget)
        assertEquals(JumpTargetResolution.Landed(1), coordinator.resolvePendingJump(listOf(message(Uuid.random()), message(target))))
        assertNull(coordinator.pendingTarget)
        assertTrue(harness.reported.isEmpty())
    }

    @Test
    fun aMomentTarget_landsOnItsStatusLine() = runTest {
        val target = Uuid.random()
        val line = MessageListContentModel.Moment(listOf(Uuid.random(), target), alice, "Alice", false, baseTime)
        val state = stateWith(listOf(message(Uuid.random())))
        val harness = Harness(windowIds = emptyList(), onDisk = setOf(target))
        val coordinator = harness.coordinator(this, state)

        coordinator.jumpTo(conversationId, target)
        runCurrent()

        assertEquals(JumpTargetResolution.Landed(1), coordinator.resolvePendingJump(listOf(message(Uuid.random()), line)))
        assertNull(coordinator.pendingTarget)
    }

    @Test
    fun whatStopsAJumpIsReportedAndNothingStaysArmed() = runTest {
        for (outcome in listOf(AroundMessage.NotHere, AroundMessage.NotSynced)) {
            val target = Uuid.random()
            val state = stateWith(listOf(message(Uuid.random())))
            val harness = Harness(windowIds = emptyList()).apply { fetch = { outcome } }
            val coordinator = harness.coordinator(this, state)

            coordinator.jumpTo(conversationId, target)
            runCurrent()

            assertEquals(listOf<Pair<Uuid, Any>>(target to outcome), harness.reported)
            assertEquals(if (outcome == AroundMessage.NotSynced) listOf(target) else emptyList(), harness.awaited)
            assertAtRest(state.value, coordinator)
            assertNull(state.value.scrollPosition)
        }
    }

    @Test
    fun aJumpThatBreaksIsReportedToo() = runTest {
        val target = Uuid.random()
        val broken = IllegalStateException("signed out")
        val state = stateWith(emptyList())
        val harness = Harness(windowIds = emptyList()).apply { fetch = { throw broken } }
        val coordinator = harness.coordinator(this, state)

        coordinator.jumpTo(conversationId, target)
        runCurrent()

        assertEquals(listOf<Pair<Uuid, Any>>(target to broken), harness.reported)
        assertAtRest(state.value, coordinator)
    }

    @Test
    fun targetExcludedByTheExitCutoff_disarmsAndReportsInsteadOfRetryingForever() = runTest {
        val target = Uuid.random()
        val rendered = listOf(message(Uuid.random()))
        val harness = Harness(windowIds = emptyList(), onDisk = setOf(target), excludedFromView = setOf(target))
        val coordinator = harness.coordinator(this, stateWith(rendered))

        coordinator.openAt(conversationId, target, isAnnounced = false) {}

        assertEquals(JumpTargetResolution.ExcludedFromView, coordinator.resolvePendingJump(rendered))
        assertNull(coordinator.pendingTarget)
        assertEquals(listOf<Pair<Uuid, Any>>(target to "excluded"), harness.reported)
    }

    @Test
    fun jumpToExcludedTarget_reportsWithoutArmingOrLoading() = runTest {
        val target = Uuid.random()
        val state = stateWith(listOf(message(Uuid.random())))
        val harness = Harness(windowIds = listOf(target), excludedFromView = setOf(target))
        val coordinator = harness.coordinator(this, state)

        coordinator.jumpTo(conversationId, target)
        runCurrent()

        assertEquals(listOf<Pair<Uuid, Any>>(target to "excluded"), harness.reported)
        assertTrue(harness.shownFromHere.isEmpty())
        assertNull(state.value.scrollPosition)
        assertAtRest(state.value, coordinator)
    }

    @Test
    fun aSecondTapOnATargetStillBeingFetchedDoesNothing() = runTest {
        val target = Uuid.random()
        val answer = CompletableDeferred<AroundMessage>()
        val state = stateWith(emptyList())
        val harness = Harness(windowIds = emptyList()).apply { fetch = { answer.await() } }
        val coordinator = harness.coordinator(this, state)
        coordinator.jumpTo(conversationId, target)
        runCurrent()
        assertEquals(target, state.value.awaitingJumpMessageId)

        coordinator.jumpTo(conversationId, target)
        runCurrent()
        assertEquals(listOf(target), harness.fetched)

        answer.complete(AroundMessage.NotHere)
        runCurrent()
        coordinator.jumpTo(conversationId, target)
        runCurrent()
        assertEquals(listOf(target, target), harness.fetched, "once it is done, a tap jumps again")
    }

    @Test
    fun anythingThatCancelsAJumpStopsItInEveryStep() = runTest {
        val rendered = message(Uuid.random())
        val other = Uuid.random()
        val whileFetching: Harness.(CompletableDeferred<Unit>) -> Unit = { hold -> fetch = { if (it != other) hold.await(); AroundMessage.Shown } }
        val whileWaiting: Harness.(CompletableDeferred<Unit>) -> Unit = { hold ->
            fetch = { if (it != other) AroundMessage.NotSynced else AroundMessage.Shown }
            arrives = { hold.await(); true }
        }
        val ways = listOf<suspend (MessageJumpCoordinator) -> Unit>(
            { it.cancel() },
            { it.jumpTo(conversationId, other) },
            { it.jumpTo(conversationId, rendered.message.id) },
            { it.openAt(Uuid.random(), other, isAnnounced = false) {} },
        )
        for ((isAnnounced, step) in listOf(false to whileFetching, false to whileWaiting, true to whileWaiting)) for (cancel in ways) {
            val target = Uuid.random()
            val hold = CompletableDeferred<Unit>()
            val state = stateWith(listOf(rendered))
            val harness = Harness(windowIds = listOf(rendered.message.id)).apply { step(hold) }
            val coordinator = harness.coordinator(this, state)
            if (isAnnounced) coordinator.openAt(conversationId, target, isAnnounced = true) {} else coordinator.jumpTo(conversationId, target)
            runCurrent()

            cancel(coordinator)
            runCurrent()
            hold.complete(Unit)
            runCurrent()

            assertNotEquals(target, coordinator.pendingTarget)
            assertNotEquals(target, state.value.highlightedMessageId)
            assertNull(state.value.awaitingJumpMessageId)
            assertTrue(harness.reported.isEmpty())
            assertFalse(target in harness.window)
        }
    }

    @Test
    fun aJumpThatHasLoadedButIsntDrawnYetIsCancelledToo() = runTest {
        val target = Uuid.random()
        val state = stateWith(emptyList())
        val coordinator = Harness(windowIds = emptyList(), onDisk = setOf(target)).coordinator(this, state)
        coordinator.jumpTo(conversationId, target)
        runCurrent()

        coordinator.cancel()

        assertAtRest(state.value, coordinator)
        assertEquals(JumpTargetResolution.Pending, coordinator.resolvePendingJump(listOf(message(target))))
    }

    @Test
    fun aTargetAnotherLoadBringsEndsTheJumpHoweverItsOwnLoadEnds() = runTest {
        val ends = listOf<suspend () -> AroundMessage>({ AroundMessage.Shown }, { AroundMessage.NotHere }, { throw IllegalStateException("offline") })
        for (end in ends) {
            val target = Uuid.random()
            val hold = CompletableDeferred<Unit>()
            val state = stateWith(emptyList())
            val harness = Harness(windowIds = emptyList()).apply { fetch = { hold.await(); end() } }
            val coordinator = harness.coordinator(this, state)
            coordinator.jumpTo(conversationId, target)
            runCurrent()

            assertEquals(JumpTargetResolution.Landed(0), coordinator.resolvePendingJump(listOf(message(target))))
            assertNull(state.value.awaitingJumpMessageId)
            hold.complete(Unit)
            runCurrent()

            assertEquals(emptyList(), harness.reported)
            assertEquals(target, state.value.highlightedMessageId)
            assertNull(coordinator.pendingTarget)
        }
    }

    @Test
    fun openingAtAMessageCancelledMeanwhileStillOpensTheChatButDoesntJump() = runTest {
        val target = Uuid.random()
        val state = stateWith(emptyList())
        val harness = Harness(windowIds = emptyList())
        val coordinator = harness.coordinator(this, state)

        coordinator.openAt(conversationId, target, isAnnounced = false) { coordinator.cancel() }
        runCurrent()

        assertEquals(emptyList(), harness.fetched)
        assertAtRest(state.value, coordinator)
    }
}
