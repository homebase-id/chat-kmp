package id.homebase.chat.conversationlist

import id.homebase.api.client.KeyHeader
import id.homebase.api.common.OdinId
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.AroundMessage
import id.homebase.chat.services.MessageAppData
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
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

    private class Harness(
        windowIds: List<Uuid>,
        private val onDisk: Set<Uuid> = windowIds.toSet(),
        private val excludedFromView: Set<Uuid> = emptySet(),
    ) {
        val window = windowIds.toMutableList()
        var loadAroundCalls = 0
            private set
        val reportedUnavailable = mutableListOf<Uuid>()
        val reportedNotFilled = mutableListOf<Uuid>()
        val offline = java.io.IOException("offline")
        val behindAGap = mutableSetOf<Uuid>()
        val reportedExcluded = mutableListOf<Uuid>()

        fun coordinator(
            state: MutableStateFlow<MessageListUiState>,
            onLoadAround: suspend (Uuid) -> Unit = {},
        ) = MessageJumpCoordinator(
            messagesUiState = state,
            isMessageInWindow = { _, messageId -> window.contains(messageId) },
            isExcludedFromView = { _, messageId ->
                window.contains(messageId) && excludedFromView.contains(messageId)
            },
            loadAroundMessage = { _, messageId ->
                loadAroundCalls++
                if (messageId in behindAGap) {
                    AroundMessage.NotFilled(offline)
                } else if (!onDisk.contains(messageId)) {
                    AroundMessage.NotHere
                } else {
                    window.add(messageId)
                    onLoadAround(messageId)
                    AroundMessage.Shown
                }
            },
            reportNotShown = { _, messageId, outcome ->
                if (outcome is AroundMessage.NotFilled) reportedNotFilled.add(messageId) else reportedUnavailable.add(messageId)
            },
            reportExcluded = { _, messageId -> reportedExcluded.add(messageId) },
        )
    }

    private fun stateWith(items: List<MessageListContentModel>) =
        MutableStateFlow(MessageListUiState(messages = items.toPersistentList()))

    @Test
    fun aTargetThatCouldntBeLoadedIsNotCalledGone_andNothingStaysArmed() = runTest {
        val target = Uuid.random()
        val state = stateWith(emptyList())
        val harness = Harness(windowIds = emptyList(), onDisk = setOf(target)).apply { behindAGap += target }
        val coordinator = harness.coordinator(state)

        coordinator.jumpToMessage(conversationId, target)

        assertEquals(listOf(target), harness.reportedNotFilled)
        assertEquals(emptyList(), harness.reportedUnavailable)
        assertNull(coordinator.pendingTarget)
        assertNull(state.value.highlightedMessageId)
    }

    @Test
    fun inWindowTarget_scrollsAndHighlightsWithoutLoading() = runTest {
        val target = Uuid.random()
        val items = listOf(message(Uuid.random()), message(target), message(Uuid.random()))
        val state = stateWith(items)
        val harness = Harness(windowIds = items.map { it.message.id })
        val coordinator = harness.coordinator(state)

        coordinator.jumpToMessage(conversationId, target)

        assertEquals(0, harness.loadAroundCalls)
        val scroll = assertNotNull(state.value.scrollPosition)
        assertEquals(1, scroll.firstVisibleItemIndex)
        assertTrue(scroll.triggerScroll)
        assertEquals(target, state.value.highlightedMessageId)
        assertNull(coordinator.pendingTarget)
    }

    @Test
    fun outOfWindowTarget_loadsAroundThenResolvesOnNextEmission() = runTest {
        val target = Uuid.random()
        val loadedItems = listOf(message(Uuid.random()), message(target))
        val state = stateWith(listOf(message(Uuid.random())))
        val harness = Harness(
            windowIds = state.value.messages.map { (it as MessageListContentModel.Message).message.id },
            onDisk = setOf(target),
        )
        val coordinator = harness.coordinator(state)

        coordinator.jumpToMessage(conversationId, target)

        assertEquals(1, harness.loadAroundCalls)
        assertEquals(target, coordinator.pendingTarget)
        assertNull(state.value.scrollPosition)
        assertEquals(target, state.value.highlightedMessageId)

        assertEquals(
            JumpTargetResolution.Landed(1),
            coordinator.resolvePendingJump(loadedItems),
        )
        assertNull(coordinator.pendingTarget)
        assertTrue(harness.reportedUnavailable.isEmpty())
    }

    @Test
    fun aMomentTarget_landsOnItsStatusLine() = runTest {
        val target = Uuid.random()
        val line = MessageListContentModel.Moment(listOf(Uuid.random(), target), alice, "Alice", false, baseTime)
        val state = stateWith(listOf(message(Uuid.random())))
        val harness = Harness(windowIds = emptyList(), onDisk = setOf(target))
        val coordinator = harness.coordinator(state)

        coordinator.jumpToMessage(conversationId, target)

        assertEquals(JumpTargetResolution.Landed(1), coordinator.resolvePendingJump(listOf(message(Uuid.random()), line)))
        assertNull(coordinator.pendingTarget)
    }

    @Test
    fun outOfWindowTarget_staysArmedUntilTheTargetLands() = runTest {
        val target = Uuid.random()
        val state = stateWith(listOf(message(Uuid.random())))
        val harness = Harness(windowIds = emptyList(), onDisk = setOf(target))
        val coordinator = harness.coordinator(state)

        coordinator.jumpToMessage(conversationId, target)

        assertEquals(
            JumpTargetResolution.Pending,
            coordinator.resolvePendingJump(listOf(message(Uuid.random()))),
        )
        assertEquals(target, coordinator.pendingTarget)
    }

    @Test
    fun missingTarget_reportsUnavailableAndClearsTheJump() = runTest {
        val target = Uuid.random()
        val state = stateWith(listOf(message(Uuid.random())))
        val harness = Harness(windowIds = emptyList(), onDisk = emptySet())
        val coordinator = harness.coordinator(state)

        coordinator.jumpToMessage(conversationId, target)

        assertEquals(listOf(target), harness.reportedUnavailable)
        assertNull(coordinator.pendingTarget)
        assertNull(state.value.highlightedMessageId)
        assertNull(state.value.scrollPosition)
    }

    @Test
    fun targetExcludedByTheExitCutoff_disarmsAndReportsInsteadOfRetryingForever() = runTest {
        val target = Uuid.random()
        val rendered = listOf(message(Uuid.random()))
        val state = stateWith(rendered)
        val harness = Harness(
            windowIds = rendered.map { it.message.id } + target,
            excludedFromView = setOf(target),
        )
        val coordinator = harness.coordinator(state)

        coordinator.arm(conversationId, target)

        assertEquals(
            JumpTargetResolution.ExcludedFromView,
            coordinator.resolvePendingJump(rendered),
        )
        assertNull(coordinator.pendingTarget)
        assertEquals(listOf(target), harness.reportedExcluded)
        assertTrue(harness.reportedUnavailable.isEmpty())
    }

    @Test
    fun jumpToExcludedTarget_reportsWithoutArmingOrReseeding() = runTest {
        val target = Uuid.random()
        val state = stateWith(listOf(message(Uuid.random())))
        val harness = Harness(windowIds = listOf(target), excludedFromView = setOf(target))
        val coordinator = harness.coordinator(state)

        coordinator.jumpToMessage(conversationId, target)

        assertEquals(listOf(target), harness.reportedExcluded)
        assertNull(coordinator.pendingTarget)
        assertEquals(0, harness.loadAroundCalls)
        assertNull(state.value.scrollPosition)
        assertNull(state.value.highlightedMessageId)
    }

    @Test
    fun aSecondTapOnATargetStillBeingFetchedDoesNothing() = runTest {
        val target = Uuid.random()
        val harness = Harness(windowIds = emptyList(), onDisk = setOf(target))
        val fetched = CompletableDeferred<Unit>()
        val coordinator = harness.coordinator(stateWith(emptyList())) { fetched.await() }
        val first = launch { coordinator.jumpToMessage(conversationId, target) }
        runCurrent()

        coordinator.jumpToMessage(conversationId, target)
        assertEquals(1, harness.loadAroundCalls)

        fetched.complete(Unit)
        first.join()
        assertEquals(target, coordinator.pendingTarget)
        harness.window.clear()
        coordinator.jumpToMessage(conversationId, target)
        assertEquals(2, harness.loadAroundCalls, "once it is done, a tap jumps again")
    }

    @Test
    fun aJumpStillBeingFetchedGivesWayToTheNextOneAndToOpeningAChat() = runTest {
        val target = Uuid.random()
        val other = Uuid.random()
        val rendered = message(Uuid.random())
        val next = listOf<suspend (MessageJumpCoordinator) -> Unit>(
            { it.jumpToMessage(conversationId, other) },
            { it.jumpToMessage(conversationId, rendered.message.id) },
            { it.arm(Uuid.random(), null) },
        )
        for (supersede in next) {
            val harness = Harness(windowIds = listOf(rendered.message.id), onDisk = setOf(target, other))
            val coordinator = harness.coordinator(stateWith(listOf(rendered))) { if (it == target) awaitCancellation() }
            val first = launch { coordinator.jumpToMessage(conversationId, target) }
            runCurrent()

            supersede(coordinator)
            first.join()

            assertTrue(first.isCancelled)
            assertNotEquals(target, coordinator.pendingTarget)
            assertTrue(harness.reportedUnavailable.isEmpty() && harness.reportedNotFilled.isEmpty())
        }
    }

    @Test
    fun ensureWindowContains_skipsTheReseedWhenTheWindowAlreadyHoldsTheTarget() = runTest {
        val target = Uuid.random()
        val state = stateWith(listOf(message(target)))
        val harness = Harness(windowIds = listOf(target))
        val coordinator = harness.coordinator(state)

        assertEquals(AroundMessage.Shown, coordinator.ensureWindowContains(conversationId, target))
        assertEquals(0, harness.loadAroundCalls)
    }

    @Test
    fun ensureWindowContains_missDoesNotReport_soANotificationTapCanWaitInstead() = runTest {
        // The conversation-open path decides what a miss means: on a notification tap it
        // is "not synced yet" and gets a bounded wait, so reporting here would claim a
        // deletion before the waiter ever runs.
        val target = Uuid.random()
        val state = stateWith(listOf(message(Uuid.random())))
        val harness = Harness(windowIds = emptyList(), onDisk = emptySet())
        val coordinator = harness.coordinator(state)

        assertEquals(AroundMessage.NotHere, coordinator.ensureWindowContains(conversationId, target))
        assertEquals(1, harness.loadAroundCalls)
        assertTrue(harness.reportedUnavailable.isEmpty())
    }
}
