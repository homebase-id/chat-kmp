@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.JumpTargetResolution
import id.homebase.chat.conversationlist.JumpTargetWaiter
import id.homebase.chat.conversationlist.MessageJumpCoordinator
import id.homebase.chat.conversationlist.MessageListContentModel
import id.homebase.chat.conversationlist.MessageListUiState
import id.homebase.chat.conversationlist.notificationTrigger
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** A jump to a message, from the tap to where the list goes, with our server answering and the chat's window as it is. */
internal class MessageJumpTest : ChatOnDeviceTest() {

    /** The open chat, put together as the view model does it. */
    private inner class Chat(val device: Device, private val scope: TestScope) {
        val state = MutableStateFlow(MessageListUiState())
        val landed = mutableListOf<Uuid>()
        val reported = mutableListOf<Any>()
        private val arrivals = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        var syncsAskedFor = 0

        private val waiter = JumpTargetWaiter(arrivals, isMessageLocal = { device.stream.getMessage(it) != null }, requestSync = { syncsAskedFor++ })
        val jumps = MessageJumpCoordinator(
            scope = scope.backgroundScope,
            messagesUiState = state,
            isMessageInWindow = device.stream::isMessageInWindow,
            isMessageShown = device.stream::isMessageShown,
            isExcludedFromView = { _, _ -> false },
            showFromHere = device.stream::showAround,
            fetch = device.stream::fetchAround,
            awaitArrival = waiter::awaitArrival,
            reportNotShown = { _, _, outcome -> reported += outcome },
            reportExcluded = { _, messageId -> reported += messageId },
            reportFailed = { _, _, cause -> reported += cause },
        )

        init {
            scope.backgroundScope.launch {
                device.stream.observeMessages(conversationId).collect { data ->
                    if (data !is ChatMessagesData.Messages || device.stream.reloadIfNothingShows(conversationId, data)) return@collect
                    val rows = data.shown.map { MessageListContentModel.Message(it) }
                    val target = jumps.pendingTarget
                    if (jumps.resolvePendingJump(rows, data::hides) is JumpTargetResolution.Landed) landed += checkNotNull(target)
                    state.update { it.copy(messages = rows.toPersistentList()) }
                }
            }
        }

        fun jumpTo(messageId: Uuid) = jumps.jumpTo(conversationId, messageId)

        suspend fun openAt(messageId: Uuid, isAnnounced: Boolean = false) =
            jumps.openAt(conversationId, messageId, isAnnounced) { device.stream.loadConversation(conversationId) }

        /** Blocking: a test that suspends lets virtual time run on, past the end of the wait. */
        fun arrives(message: Sent) {
            runBlocking { device.app.commit(device.file(message)) }
            arrivals.tryEmit(Unit)
        }

        /** The database and the server answer on threads of their own. */
        fun until(what: String, isSo: () -> Boolean) {
            val giveUpAt = System.nanoTime() + 5_000_000_000
            while (true) {
                scope.runCurrent()
                if (isSo()) return
                check(System.nanoTime() < giveUpAt) { "never: $what; landed=$landed reported=$reported asked=${device.server.cursors()} lookups=${device.server.lookups}" }
                Thread.sleep(2)
            }
        }

        fun assertNothingLeftOfTheJump() {
            assertNull(jumps.pendingTarget)
            assertNull(state.value.highlightedMessageId)
            assertNull(state.value.awaitingJumpMessageId)
        }
    }

    /** A chat of [count] whose first sync brought the newest one only, open at that. */
    private fun openChat(count: Int = 400, alsoHere: (Server) -> List<Sent> = { emptyList() }, check: suspend TestScope.(Chat) -> Unit) = onDevice(Server(count)) { device ->
        device.has(*alsoHere(device.server).toTypedArray(), device.server.messages.last(), completeSince = after(count - 1))
        device.stream.loadConversation(conversationId)
        check(Chat(device, this).also { chat -> chat.until("the chat is drawn") { chat.state.value.messages.isNotEmpty() } })
    }

    /** One I deleted keeps its id until our server has answered, in a quote of it and in the window, where it is hidden. */
    @Test
    fun aJumpToAMessageFromBeforeTheStartSaysItIsGone() = onDevice(Server(20)) { device ->
        val messages = device.server.messages
        val files = messages.map { device.file(it) }
        files.forEach { device.app.commit(it) }
        device.has(completeSince = 0)
        device.stream.loadConversation(conversationId)
        comesLive(device, files.take(5).map { file ->
            device.app.deleted(file).let { it.copy(fileMetadata = it.fileMetadata.copy(appData = it.fileMetadata.appData.copy(uniqueId = file.uniqueId()))) }
        })
        val chat = Chat(device, this)
        chat.until("only what is left is drawn") { chat.state.value.messages.size == 15 }
        assertTrue(device.stream.isMessageInWindow(conversationId, messages[3].id), "or there is nothing to get wrong")

        chat.jumpTo(messages[3].id)

        chat.until("it says so") { chat.reported.isNotEmpty() }
        assertEquals(listOf<Any>(AroundMessage.NotHere), chat.reported)
        chat.assertNothingLeftOfTheJump()
    }

    private val Device.requests get() = server.asked.map { it.resultOptionsRequest.maxRecords }

    @Test
    fun aMessageThatIsntHereIsLookedUpAndTheChatFilledDownToIt() = openChat { chat ->
        val messages = chat.device.server.messages
        val before = chat.device.window
        val hold = CompletableDeferred<Unit>().also { chat.device.server.hold = it }

        chat.jumpTo(messages[100].id)
        chat.until("the chat is being filled") { chat.device.server.asked.isNotEmpty() }
        assertSame(before, chat.device.window, "the chat stays as it is meanwhile")
        assertEquals(messages[100].id, chat.state.value.awaitingJumpMessageId)
        hold.complete(Unit)
        chat.until("the jump landed") { chat.landed.isNotEmpty() && chat.state.value.awaitingJumpMessageId == null }

        assertEquals(listOf(messages[100].id), chat.landed)
        assertEquals(listOf(messages[100].id), chat.device.server.lookups)
        assertEquals(listOf(1000, page), chat.device.requests)
        assertEquals(from(messages[100].at, 0), chat.device.server.cursors().first()?.stop)
        chat.device.assertShows(messages.subList(100 - page / 2, 101 + page / 2))
        while (chat.device.window.hasNewerMessages) chat.device.stream.loadNewerMessages(conversationId)
        chat.device.assertShows(messages.drop(400 - chat.device.window.messages.size))
        assertEquals(emptyList(), chat.reported)
    }

    @Test
    fun oneThatIsHereWithOthersMissingAfterItNeedsNoLookup() = openChat(alsoHere = { listOf(it.messages[100]) }) { chat ->
        val messages = chat.device.server.messages
        chat.jumpTo(messages[100].id)
        chat.until("the jump landed") { chat.landed.isNotEmpty() }
        assertEquals(emptyList(), chat.device.server.lookups)
        assertEquals(listOf(1000, page), chat.device.requests)
        chat.device.assertShows(messages.subList(100 - page / 2, 101 + page / 2))
    }

    @Test
    fun oneThatIsHereIsShownWithNoRequestAndNoBar() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = 0)
        device.stream.loadConversation(conversationId)
        val chat = Chat(device, this)
        val bar = mutableListOf<Uuid?>()
        backgroundScope.launch { chat.state.collect { bar += it.awaitingJumpMessageId } }

        chat.jumpTo(messages[100].id)
        chat.until("the jump landed") { chat.landed.isNotEmpty() }

        assertEquals(emptyList(), device.server.lookups)
        assertEquals(emptyList(), device.server.asked)
        assertEquals(setOf<Uuid?>(null), bar.toSet())
    }

    @Test
    fun aDeviceThatSyncedBeforeThisFillsFromItsOldestMessage() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(120).toTypedArray(), completeSince = null)
        device.stream.loadConversation(conversationId)
        val chat = Chat(device, this)

        chat.jumpTo(messages[100].id)
        chat.until("the jump landed") { chat.landed.isNotEmpty() }

        assertEquals(QueryBatchCursor(paging = from(messages[280].at), stop = from(messages[100].at, 0)), device.server.cursors().first())
        device.assertShows(messages.subList(100 - page / 2, 101 + page / 2))
    }

    @Test
    fun whileTheFirstSyncStillRunsItFillsFromTheNewest() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.app.commit(device.file(messages[390]))
        device.stream.loadConversation(conversationId)
        val chat = Chat(device, this)

        chat.jumpTo(messages[100].id)
        chat.until("the jump landed") { chat.landed.isNotEmpty() }

        assertEquals(QueryBatchCursor(stop = from(messages[100].at, 0)), device.server.cursors().first())
        device.assertShows(messages.subList(100 - page / 2, 101 + page / 2))
    }

    /** An old message a reaction brought, on such a device: what lies between it and the others was never here. */
    @Test
    fun aLoneOldMessageThereDoesntHideTheGapAfterIt() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(messages[10], *messages.takeLast(120).toTypedArray(), completeSince = null)
        device.stream.loadConversation(conversationId)
        val chat = Chat(device, this)

        chat.jumpTo(messages[100].id)
        chat.until("the jump landed") { chat.landed.isNotEmpty() }

        assertEquals(QueryBatchCursor(paging = from(messages[280].at), stop = from(messages[100].at, 0)), device.server.cursors().first())
        device.scrollUpToTheOldestHere()
        assertTrue(device.window.messages.none { it.id == messages[10].id }, "hidden until the chat is filled that far")
        device.assertShows(device.server.messages.drop(100 - page).take(device.window.messages.size))
    }

    @Test
    fun oneASyncIsStillToBringIsWaitedFor() = openChat { chat ->
        val late = chat.device.server.add(at = 500 * STEP)
        val before = chat.device.window
        chat.jumpTo(late.id)
        chat.until("it waits") { chat.syncsAskedFor == 1 }
        assertEquals(late.id, chat.state.value.awaitingJumpMessageId)
        assertEquals(emptyList(), chat.device.server.asked)
        assertSame(before, chat.device.window)

        chat.arrives(late)
        chat.until("the jump landed") { chat.landed.isNotEmpty() && chat.state.value.awaitingJumpMessageId == null }
        assertEquals(listOf(late.id), chat.landed)
        assertEquals(emptyList(), chat.reported)
    }

    @Test
    fun oneNoSyncBringsHasntArrivedYet() = openChat { chat ->
        val late = chat.device.server.add(at = 500 * STEP)
        val before = chat.device.window
        chat.jumpTo(late.id)
        chat.until("it waits") { chat.syncsAskedFor == 1 }
        advanceTimeBy(16.seconds)
        chat.until("it gave up") { chat.reported.isNotEmpty() }
        assertEquals(listOf<Any>(AroundMessage.NotSynced), chat.reported)
        assertSame(before, chat.device.window)
        chat.assertNothingLeftOfTheJump()
    }

    @Test
    fun oneOurServerDoesntHaveInThisChatIsNoLongerAvailable() = openChat { chat ->
        val before = chat.device.window
        val inAnotherChat = Uuid.random()
        chat.device.server.elsewhere[inAnotherChat] = serverMessage(Uuid.random(), 1_000, inAnotherChat)
        for (target in listOf(Uuid.random(), inAnotherChat)) {
            chat.reported.clear()
            chat.jumpTo(target)
            chat.until("it is reported") { chat.reported.isNotEmpty() }
            assertEquals(listOf<Any>(AroundMessage.NotHere), chat.reported)
            assertSame(before, chat.device.window)
            chat.assertNothingLeftOfTheJump()
        }
        assertEquals(emptyList(), chat.device.server.asked)
    }

    @Test
    fun aLookupThatFailsSaysSoAndTheNextTapTriesAgain() = openChat { chat ->
        val before = chat.device.window
        val target = chat.device.server.messages[100].id
        val failures = listOf<(Boolean) -> Unit>({ chat.device.server.offline = it }, { chat.device.server.isBehindAProxy = it })
        for ((n, fails) in failures.withIndex()) {
            fails(true)
            chat.reported.clear()
            // A proxy knows no message at all.
            chat.jumpTo(if (n == 0) target else Uuid.random())
            chat.until("it is reported") { chat.reported.isNotEmpty() }
            assertIs<Exception>(chat.reported.single())
            assertSame(before, chat.device.window)
            chat.assertNothingLeftOfTheJump()
            assertEquals(n + 1, chat.device.server.lookups.size, "nothing asks again by itself")
            fails(false)
        }

        chat.jumpTo(target)
        chat.until("the jump landed") { chat.landed.isNotEmpty() }
    }

    @Test
    fun aFillThatFailsHalfwayLeavesTheChatWhereItWasAndGoesOnFromThereNextTime() = openChat(1300) { chat ->
        val messages = chat.device.server.messages
        val before = chat.device.window
        chat.device.server.failAfter = 1
        chat.jumpTo(messages[0].id)
        chat.until("it is reported") { chat.reported.isNotEmpty() }
        assertIs<Exception>(chat.reported.single())
        assertSame(before, chat.device.window)
        chat.assertNothingLeftOfTheJump()

        chat.device.server.failAfter = Int.MAX_VALUE
        chat.device.server.asked.clear()
        chat.jumpTo(messages[0].id)
        chat.until("the jump landed") { chat.landed.isNotEmpty() }
        assertEquals(from(messages[299].at, 300), chat.device.server.cursors().first()?.paging, "what arrived isn't asked for again")
    }

    @Test
    fun aJumpCancelledDuringTheLookupMovesNothingAndSaysNothing() = openChat { chat ->
        val before = chat.device.window
        val hold = CompletableDeferred<Unit>().also { chat.device.server.holdLookup = it }
        chat.jumpTo(chat.device.server.messages[100].id)
        chat.until("it is looked up") { chat.device.server.lookups.isNotEmpty() }

        chat.jumps.cancel()
        chat.assertNothingLeftOfTheJump()
        hold.complete(Unit)

        staysAsItIs(chat, before)
        assertEquals(emptyList(), chat.device.server.asked)
    }

    @Test
    fun aJumpCancelledDuringTheFillKeepsWhatWasFetched() = openChat(1300) { chat ->
        val messages = chat.device.server.messages
        val before = chat.device.window
        val hold = CompletableDeferred<Unit>()
        chat.device.server.beforeAnswering = { nth -> if (nth == 2) hold.await() }
        chat.jumpTo(messages[0].id)
        chat.until("the second thousand is asked for") { chat.device.server.asked.size == 2 }

        chat.jumps.cancel()
        chat.assertNothingLeftOfTheJump()
        hold.complete(Unit)

        staysAsItIs(chat, before)
        assertEquals(from(messages[299].at, 300), ChatFilledFrom.of(chat.device.app.dbm, conversationId))
    }

    private fun staysAsItIs(chat: Chat, before: MessageWindow) {
        repeat(50) { chat.until("") { true }; Thread.sleep(2) }
        assertSame(before, chat.device.window)
        assertEquals(emptyList(), chat.landed)
        assertEquals(emptyList(), chat.reported)
        chat.assertNothingLeftOfTheJump()
    }

    @Test
    fun aChatOpenedAtAMessageThatIsntHereShowsWhatIsBeforeOurServerAnswers() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(10).toTypedArray(), completeSince = after(390))
        val hold = CompletableDeferred<Unit>().also { device.server.holdLookup = it }
        val chat = Chat(device, this)

        chat.openAt(messages[100].id)
        chat.until("the chat is drawn") { chat.state.value.messages.size == 10 }
        assertEquals(messages[100].id, chat.state.value.awaitingJumpMessageId)
        assertEquals(emptyList(), chat.landed)

        hold.complete(Unit)
        chat.until("the jump landed") { chat.landed.isNotEmpty() }
        device.assertShows(messages.subList(100 - page / 2, 101 + page / 2))
    }

    @Test
    fun theChatFillsBesideTheJumpAndNothingIsAskedForTwice() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(10).toTypedArray(), completeSince = after(390))
        val bothRun = CompletableDeferred<Unit>()
        device.server.holdLookup = bothRun
        device.server.hold = CompletableDeferred<Unit>().also { hold -> bothRun.invokeOnCompletion { hold.complete(Unit) } }
        val chat = Chat(device, this)

        chat.openAt(messages[100].id)
        val filling = backgroundScope.launch { device.stream.fillWindow(conversationId) }
        chat.until("both ask") { device.server.asked.isNotEmpty() && device.server.lookups.isNotEmpty() }
        bothRun.complete(Unit)
        chat.until("both are done") { chat.landed.isNotEmpty() && filling.isCompleted }

        assertEquals(listOf(page, 1000, page), device.requests)
        assertEquals(device.server.cursors().size, device.server.cursors().distinctBy { it?.paging }.size)
        device.assertShows(messages.subList(100 - page / 2, 101 + page / 2))
    }

    @Test
    fun aMessageTheChatsOwnLoadBringsIsWhereTheListStays() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(10).toTypedArray(), completeSince = after(390))
        val hold = CompletableDeferred<Unit>().also { device.server.holdLookup = it }
        val chat = Chat(device, this)

        chat.openAt(messages[380].id)
        backgroundScope.launch { device.stream.fillWindow(conversationId) }
        chat.until("the list is there") { chat.landed.isNotEmpty() }
        assertNull(chat.state.value.awaitingJumpMessageId)
        val filled = device.window
        hold.complete(Unit)
        repeat(50) { chat.until("") { true }; Thread.sleep(2) }

        assertSame(filled, device.window)
        assertEquals(listOf(messages[380].id), chat.landed)
        assertEquals(emptyList(), chat.reported)
    }

    @Test
    fun aNotificationsMessageThatCameWhileTheChatOpenedAsksForNothing() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(10).toTypedArray(), completeSince = after(390))
        val announced = device.server.add(at = 401 * STEP)
        val chat = Chat(device, this)

        chat.jumps.openAt(conversationId, announced.id, isAnnounced = true) {
            device.app.commit(device.file(announced))
            device.stream.loadConversation(conversationId)
        }
        chat.until("the jump landed") { chat.landed == listOf(announced.id) }

        assertEquals(0, chat.syncsAskedFor)
        assertEquals(emptyList(), device.server.lookups)
        assertEquals(emptyList(), device.server.asked)
    }

    @Test
    fun aChatOpenedAtAMessageThatIsHereAsksForNothing() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = 0)
        val chat = Chat(device, this)
        chat.openAt(messages[100].id)
        chat.until("it opened there") { chat.landed.isNotEmpty() }
        device.assertShows(messages.subList(100 - page / 2, 101 + page / 2))
        assertEquals(emptyList(), device.server.lookups)
        assertEquals(emptyList(), device.server.asked)
        assertNull(chat.state.value.awaitingJumpMessageId)
    }

    @Test
    fun theReminderOfAnOldEventFindsItsMessage() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(10).toTypedArray(), completeSince = after(390))
        val chat = Chat(device, this)

        chat.openAt(messages[100].id, notificationTrigger("frodo.test", self = OdinId("frodo.test")).isAnnounced)
        chat.until("the jump landed") { chat.landed == listOf(messages[100].id) }

        assertEquals(listOf(messages[100].id), device.server.lookups)
        assertEquals(0, chat.syncsAskedFor)
        assertEquals(emptyList(), chat.reported)
    }

    @Test
    fun aNotificationsMessageIsWaitedForBeforeAnyLookup() = listOf(true, false).forEach { itComes ->
        onDevice(Server(400)) { device ->
            val messages = device.server.messages
            device.has(*messages.takeLast(10).toTypedArray(), completeSince = after(390))
            val announced = device.server.add(at = 401 * STEP)
            val chat = Chat(device, this)

            chat.openAt(announced.id, notificationTrigger("sam.test", self = OdinId("frodo.test")).isAnnounced)
            chat.until("it waits, with the newest shown") { chat.syncsAskedFor == 1 && chat.state.value.messages.size == 10 }
            assertEquals(announced.id, chat.state.value.awaitingJumpMessageId)
            assertEquals(emptyList(), device.server.lookups)
            if (itComes) {
                chat.arrives(announced)
                chat.until("the jump landed") { chat.landed == listOf(announced.id) }
                assertEquals(emptyList(), chat.reported)
            } else {
                advanceTimeBy(16.seconds)
                chat.until("it gave up") { chat.reported == listOf<Any>(AroundMessage.NotSynced) }
                chat.assertNothingLeftOfTheJump()
            }
            assertEquals(if (itComes) emptyList() else listOf(announced.id), device.server.lookups)
            assertEquals(emptyList(), device.server.asked)
        }
    }

    @Test
    fun anOlderNotificationsMessageIsFoundOnceNoSyncBroughtIt() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(10).toTypedArray(), completeSince = after(390))
        val chat = Chat(device, this)

        chat.openAt(messages[100].id, isAnnounced = true)
        chat.until("it waits") { chat.syncsAskedFor == 1 }
        advanceTimeBy(16.seconds)
        chat.until("the jump landed") { chat.landed == listOf(messages[100].id) }
        assertEquals(emptyList(), chat.reported)
    }

    @Test
    fun aNotificationsMessageWeCantGetHasntArrivedYet() = listOf(true, false).forEach { isOffline ->
        onDevice(Server(400)) { device ->
            device.has(*device.server.messages.takeLast(10).toTypedArray(), completeSince = after(390))
            device.server.offline = isOffline
            val chat = Chat(device, this)

            chat.openAt(Uuid.random(), isAnnounced = true)
            chat.until("it waits") { chat.syncsAskedFor == 1 }
            advanceTimeBy(16.seconds)
            chat.until("it gave up") { chat.reported == listOf<Any>(AroundMessage.NotSynced) }
            chat.assertNothingLeftOfTheJump()
            assertEquals(1, device.server.lookups.size)
        }
    }
}
