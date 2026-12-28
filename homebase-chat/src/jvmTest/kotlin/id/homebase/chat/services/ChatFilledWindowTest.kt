@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import id.homebase.api.client.drives.QueryBatchSortField
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.poll.PollDescriptor
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** What a chat shows of what is on the device, and how it fills itself from the server, which has a message every other day. */
internal class ChatFilledWindowTest : ChatOnDeviceTest() {

    @Test
    fun aChatWithNothingOnTheDeviceFillsAWindowWhenOpened() = onDevice(Server(200)) { device ->
        device.has(completeSince = after(200))

        device.open()

        assertEquals(listOf<QueryBatchCursor?>(QueryBatchCursor(paging = from(after(200) + DAY, 0))), device.server.cursors())
        assertEquals(page, device.server.asked.single().resultOptionsRequest.maxRecords)
        device.assertShows(device.server.messages.takeLast(page))
        assertTrue(device.window.serverHasMoreOlder)
    }

    @Test
    fun oneMessageIsFilledUpToo() = onDevice(Server(200)) { device ->
        device.has(device.server.messages.last(), completeSince = after(199))
        device.open()
        assertEquals(1, device.server.asked.size)
        device.assertShows(device.server.messages.takeLast(page + 1))
    }

    @Test
    fun aFullWindowAsksForNothing() = onDevice(Server(200)) { device ->
        device.has(*device.server.messages.takeLast(100).toTypedArray(), completeSince = after(100))
        device.open()
        assertEquals(emptyList(), device.server.asked)
        device.assertShows(device.server.messages.takeLast(page))
        assertTrue(device.window.hasOlderMessages)
    }

    @Test
    fun aShortChatAsksOnceEver() = onDevice(Server(3)) { device ->
        device.has(completeSince = after(3))
        device.open()
        device.assertShows(device.server.messages)
        assertFalse(device.window.serverHasMoreOlder)

        device.restarted().open()
        assertEquals(1, device.server.asked.size)
    }

    @Test
    fun whenTheFirstSyncGotAllThereIsNothingToAskFor() = onDevice(Server(3)) { device ->
        device.has(*device.server.messages.toTypedArray(), completeSince = 0)
        device.open()
        device.assertShows(device.server.messages)
        assertFalse(device.window.serverHasMoreOlder)
        assertEquals(emptyList(), device.server.asked)
    }

    @Test
    fun scrollingUpLoadsWindowAfterWindowToTheStart() = onDevice(Server(200)) { device ->
        device.has(completeSince = after(200))
        device.open()

        device.scrollUp()
        device.assertShows(device.server.messages.takeLast(2 * page))
        device.scrollUp()

        device.assertShows(device.server.messages)
        assertFalse(device.window.serverHasMoreOlder)
        assertEquals(
            listOf<QueryBatchCursor?>(
                QueryBatchCursor(paging = from(after(200) + DAY, 0)), QueryBatchCursor(paging = from(126 * STEP, 126)), QueryBatchCursor(paging = from(51 * STEP, 51)),
            ),
            device.server.cursors(),
        )
        device.scrollUp()
        assertEquals(3, device.server.asked.size)
    }

    @Test
    fun anIslandIsHiddenUntilTheChatIsFilledPastIt() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        val island = messages[100]
        device.has(island, messages.last(), completeSince = after(199))
        device.stream.loadConversation(conversationId)
        device.assertShows(messages.takeLast(1))

        device.stream.fillWindow(conversationId)
        device.assertShows(messages.takeLast(page + 1))
        assertTrue(device.stream.fetchMessages(conversationId).records.any { it.id == island.id }, "search and the rest still find it")

        device.scrollUp()
        device.assertShows(messages.takeLast(2 * page + 1))
    }

    @Test
    fun anEditOfAnIslandDoesntBringItIntoTheOpenChat() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(messages.last(), completeSince = after(199))
        device.open()
        val surfaced = CompletableDeferred<Unit>()
        val edited = listOf(messages[10], messages.last()).map { device.file(it) }
        device.app.onSurfaced = { if (it.size == edited.size) surfaced.complete(Unit) }

        runCurrent()
        device.app.eventBus.emit(BackendEvent.DataEvent.BatchReceived(ChatMessageStreamTestFixture.chatDriveId, edited))
        surfaced.await()

        device.assertShows(messages.takeLast(page + 1))
        assertEquals(edited[1].fileId, device.window.messages.last().fileId, "an edit of one it shows does")
    }

    @Test
    fun aFailedLoadWaitsForTryAgain() = onDevice(Server(200)) { device ->
        device.has(device.server.messages.last(), completeSince = after(199))
        device.server.offline = true

        assertFailsWith<Exception> { device.open() }

        assertNotNull(device.window.olderFromServerFailure)
        assertFalse(device.window.isLoadingOlderFromServer)
        assertEquals(1, device.server.asked.size)
        device.assertShows(device.server.messages.takeLast(1))

        device.server.offline = false
        device.stream.loadOlderMessagesFromServer(conversationId)
        assertNull(device.window.olderFromServerFailure)
        device.assertShows(device.server.messages.takeLast(page + 1))
    }

    @Test
    fun leavingTheChatIsNoFailure() = onDevice(Server(200)) { device ->
        device.has(completeSince = after(200))
        device.server.hold = CompletableDeferred()
        val opening = async { device.open() }
        while (device.server.asked.isEmpty()) kotlinx.coroutines.yield()
        opening.cancel()
        opening.join()
        assertNull(device.window.olderFromServerFailure)
        assertFalse(device.window.isLoadingOlderFromServer)
    }

    @Test
    fun aRestartOfflineShowsWhatWasFilledBefore() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(messages[10], completeSince = after(200))
        device.open()
        device.scrollUp()

        device.server.offline = true
        val again = device.restarted()
        again.open()
        again.scrollUp()
        again.assertShows(messages.takeLast(2 * page))
        assertEquals(2, device.server.asked.size)
    }

    @Test
    fun aDeviceThatSyncedBeforeThisPagesFromItsOldestMessage() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(20).toTypedArray(), completeSince = null)
        device.stream.loadConversation(conversationId)
        device.assertShows(messages.takeLast(20))
        assertNull(device.window.filledFrom)
        assertTrue(device.window.serverHasMoreOlder)

        device.stream.loadOlderMessagesFromServer(conversationId)
        assertEquals(listOf<QueryBatchCursor?>(QueryBatchCursor(paging = from(181 * STEP))), device.server.cursors())
        device.scrollUp()
        // Of the first page one was here already: without a row, ours asks for the anchor's millisecond too.
        device.assertShows(messages.takeLast(20 + 2 * page - 1))
    }

    @Test
    fun moreMessagesOfOneMillisecondThanAPageDontRepeatForever() = onDevice(Server(200) { 7_000L }) { device ->
        device.has(completeSince = 8_000)
        device.open()
        repeat(2) { device.scrollUp() }
        assertEquals(3, device.server.asked.size)
        assertFalse(device.window.serverHasMoreOlder)
        assertEquals(200, device.window.messages.distinctBy { it.id }.size)
    }

    @Test
    fun aFreshSyncStartsAllChatsOver() = onDevice(Server(200)) { device ->
        device.has(completeSince = after(200))
        device.open()
        device.has(completeSince = after(190))
        device.stream.loadConversation(conversationId)
        device.assertShows(device.server.messages.takeLast(10))
    }

    @Test
    fun aPageAskedForBeforeAFreshSyncDoesntHideTheGapItLeft() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(messages[99], completeSince = null)
        device.stream.loadConversation(conversationId)
        val hold = CompletableDeferred<Unit>().also { device.server.hold = it }
        val loading = async { device.stream.loadOlderMessagesFromServer(conversationId) }
        while (device.server.asked.isEmpty()) kotlinx.coroutines.yield()
        device.has(messages.last(), completeSince = after(199))
        hold.complete(Unit)
        loading.await()

        device.stream.loadConversation(conversationId)
        device.assertShows(messages.takeLast(1))
    }

    @Test
    fun aJumpToAnIslandFillsTheChatDownToItInOneRequest() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        val island = messages[100]
        device.has(island, messages.last(), completeSince = after(399))

        assertEquals(AroundMessage.Shown, device.stream.fetchAround(conversationId, island.id))

        assertEquals(
            listOf<QueryBatchCursor?>(QueryBatchCursor(paging = from(after(399) + DAY, 0), stop = from(island.at, 0)), QueryBatchCursor(paging = from(island.at, 0))),
            device.server.cursors(),
        )
        assertEquals(listOf(1000, page), device.server.asked.map { it.resultOptionsRequest.maxRecords })
        device.assertShows(messages.subList(100 - page / 2, 101 + page / 2))
        assertEquals(from(messages[100 - page].at, 100L - page + 1), device.window.filledFrom)
    }

    @Test
    fun aJumpFurtherThanOneRequestReachesGoesOnWithTheNext() = onDevice(Server(1300)) { device ->
        val messages = device.server.messages
        device.has(messages[0], messages.last(), completeSince = after(1299))

        assertEquals(AroundMessage.Shown, device.stream.fetchAround(conversationId, messages[0].id))

        assertEquals(listOf(1000, 1000, page), device.server.asked.map { it.resultOptionsRequest.maxRecords })
        device.assertShows(messages.take(1 + page / 2))
        assertFalse(device.window.serverHasMoreOlder)
    }

    @Test
    fun aJumpThatFailsKeepsWhatArrived() = onDevice(Server(1300)) { device ->
        val messages = device.server.messages
        device.has(messages[0], messages.last(), completeSince = after(1299))
        device.stream.loadConversation(conversationId)
        val before = device.window
        device.server.failAfter = 1

        assertFailsWith<Exception> { device.stream.fetchAround(conversationId, messages[0].id) }

        assertSame(before, device.window)
        assertEquals(from(messages[299].at, 300), ChatFilledFrom.of(device.app.dbm, conversationId))
    }

    @Test
    fun aSavedScrollPositionThatIsAnIslandOpensAtTheNewest() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(messages[10], messages.last(), completeSince = after(199))

        for (saved in listOf(messages[10].id, Uuid.random())) {
            device.stream.loadConversationAroundMessage(conversationId, saved)
            device.assertShows(messages.takeLast(1))
        }
        assertEquals(emptyList(), device.server.asked)
        assertEquals(emptyList(), device.server.lookups)
    }

    @Test
    fun whatFillingAnOpenedChatBringsIsPinnedAsWhatWasHere() = runTest {
        val poll = Server(5)
        val pinned = poll.messages[1]
        val question = poll.messages[2]
        poll.answers = {
            when (it) {
                pinned -> serverMessage(conversationId, it.at, it.id, localTags = listOf(ChatProtocol.MessagePinnedTag))
                question -> serverMessage(
                    conversationId, it.at, it.id, dataType = ChatProtocol.ChatPollMessageDataType,
                    content = OdinSystemSerializer.serialize(PollDescriptor("Lunch?", listOf("yes", "no"))),
                )
                else -> serverMessage(conversationId, it.at, it.id)
            }
        }
        val autoPinned = mutableListOf<Uuid>()
        val surfaced = mutableListOf<Uuid>()
        val app = ChatMessageStreamTestFixture.build(this, httpClient = poll.client, pinMessage = { autoPinned += it })
        app.onSurfaced = { messages -> surfaced += messages.map { it.id } }
        app.commit(app.buildMessageFile(poll.messages.last().at, uniqueId = poll.messages.last().id))

        app.stream.loadConversation(conversationId)
        app.stream.fillWindow(conversationId)

        assertEquals(listOf(question.id), autoPinned)
        assertEquals(listOf(pinned.id), app.stream.observePinnedMessages(conversationId).first { it.isNotEmpty() }.map { it.id })
        assertEquals(poll.messages.map { it.id }.toSet(), surfaced.toSet())
        assertEquals(5, surfaced.size, "each once: the one that was here isn't told of again")
        app.close()
    }

    @Test
    fun aPageThatLandsAfterAJumpDoesntJoinTheOtherWindow() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(200).toTypedArray(), completeSince = after(200))
        device.stream.loadConversation(conversationId)
        device.scrollUpToTheOldestHere()
        val hold = CompletableDeferred<Unit>().also { device.server.hold = it }
        val loading = async { device.stream.loadOlderMessagesFromServer(conversationId) }
        while (device.server.asked.isEmpty()) kotlinx.coroutines.yield()
        device.stream.loadConversationAroundMessage(conversationId, messages[350].id)

        hold.complete(Unit)
        loading.await()

        device.assertShows(messages.subList(350 - page / 2, 351 + page / 2))
        assertFalse(device.window.isLoadingOlderFromServer)
        device.scrollUp()
        device.assertShows(messages.subList(350 - page / 2 - page, 351 + page / 2))
    }

    @Test
    fun aChatOpenedWhileTheWebAppSyncsKeepsWhatItAskedFor() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.server.whileTheNewestAreAsked = { device.open() }
        sync(device, startingPoint = after(195))

        device.assertShows(messages.takeLast(page))
        device.open()
        assertEquals(1, device.server.asked.size)
        assertEquals(from(messages[200 - page].at, 200L - page + 1), device.window.filledFrom)

        device.scrollUp()
        assertEquals(2, device.server.asked.size)
        device.assertShows(messages.takeLast(2 * page))
    }

    @Test
    fun aMessageThatCameByItselfDuringTheSyncDoesntCostTheChatItsPage() = listOf(199, 197).forEach { live ->
        onDevice(Server(200)) { device ->
            val messages = device.server.messages
            device.server.whileTheNewestAreAsked = {
                device.app.commit(device.file(messages[live]))
                device.open()
                assertEquals(messages.takeLast(page).map { it.id }, device.window.messages.map { it.id }, "also those the socket missed")
            }
            sync(device, startingPoint = after(195))

            device.assertShows(messages.takeLast(page))
            device.open()
            assertEquals(listOf(null), device.server.cursors())
        }
    }

    @Test
    fun aChatIsStillLoadingWhileAnotherLoadRuns() = onDevice(Server(200)) { device ->
        device.has(completeSince = after(200))
        device.stream.loadConversation(conversationId)
        val hold = CompletableDeferred<Unit>().also { device.server.hold = it }
        val loading = async { device.stream.loadOlderMessagesFromServer(conversationId) }
        while (device.server.asked.isEmpty()) kotlinx.coroutines.yield()

        device.stream.fillWindow(conversationId)
        device.stream.loadOlderMessagesFromServer(conversationId)
        assertTrue(device.window.isLoadingOlderFromServer, "which is what tells the caller its newest may not be here yet")

        hold.complete(Unit)
        loading.await()
        device.stream.fillWindow(conversationId)
        assertFalse(device.window.isLoadingOlderFromServer)
        assertEquals(1, device.server.asked.size)
    }

    @Test
    fun aPageStillOnItsWayWhenTheSyncEndsIsShownToo() = onDevice(Server(200)) { device ->
        val hold = CompletableDeferred<Unit>()
        lateinit var opening: Job
        device.server.whileTheNewestAreAsked = {
            device.server.holdChat = hold
            opening = backgroundScope.launch(Dispatchers.Default) { device.open() }
            while (device.server.asked.none { it.resultOptionsRequest.sorting == QueryBatchSortField.UserDate }) kotlinx.coroutines.yield()
        }
        sync(device, startingPoint = after(195))
        device.assertShows(device.server.messages.takeLast(5))

        hold.complete(Unit)
        opening.join()

        device.assertShows(device.server.messages.takeLast(page))
        assertFalse(device.window.isLoadingOlderFromServer)
        assertEquals(1, device.server.asked.size)
    }

    @Test
    fun aChatOpenedWhileASyncBringsMoreOfItReachesAllOfIt() = listOf(1000, 200).forEach { atMost ->
        onDevice(Server(500)) { device ->
            val messages = device.server.messages
            device.server.whileTheNewestAreAsked = { device.open() }
            sync(device, startingPoint = null, atMost = atMost)
            assertEquals(1, device.server.asked.size)
            val shown = device.window.messages.size
            assertTrue(shown >= page)
            device.assertShows(messages.takeLast(shown))

            device.scrollUp()
            device.assertShows(messages.takeLast(shown + page))

            while (device.window.messages.first().id != messages[0].id) device.scrollUp()
            assertFalse(device.window.serverHasMoreOlder)
            assertFalse(device.window.hasOlderMessages)
            if (atMost == 1000) assertEquals(1, device.server.asked.size, "they were here")
        }
    }

    @Test
    fun aChatThatCouldntBeFilledWhileASyncRunsReachesWhatThatBrings() = onDevice(Server(500)) { device ->
        val messages = device.server.messages
        device.server.whileTheNewestAreAsked = {
            device.server.offline = true
            assertFailsWith<Exception> { device.open() }
            device.server.offline = false
        }
        sync(device, startingPoint = null)
        device.assertShows(messages.takeLast(page))
        device.scrollUp()
        device.assertShows(messages.takeLast(2 * page))
        assertEquals(1, device.server.asked.size)
    }

    @Test
    fun whatAChatAskedForBeforeThisAttemptSaysNothingAfterIt() = onDevice(Server(200)) { device ->
        val server = device.server
        server.whileTheNewestAreAsked = {
            device.open()
            server.failAfter = 0
        }
        sync(device, startingPoint = after(195), bringsAny = false)
        device.assertShows(server.messages.takeLast(page))

        later()
        server.whileTheNewestAreAsked = {}
        server.failAfter = Int.MAX_VALUE
        // While it was offline: a read marker can have passed most of them.
        repeat(100) { server.add(at = (201 + it) * STEP) }
        sync(device, startingPoint = after(295))
        device.assertShows(server.messages.takeLast(5))
        assertTrue(device.window.serverHasMoreOlder)
    }

    @Test
    fun whatAChatAskedForInAnEarlierRunOfTheAppSaysNothingEither() = onDevice(Server(200)) { device ->
        device.open()
        device.assertShows(device.server.messages.takeLast(page))

        later()
        val again = device.restarted()
        repeat(100) { device.server.add(at = (201 + it) * STEP) }
        sync(again, startingPoint = after(295))
        again.stream.loadConversation(conversationId)
        again.assertShows(device.server.messages.takeLast(5))
    }

    @Test
    fun onlyAFailureThatCanClearUpIsWorthAnotherTry() = onDevice(Server(200)) { device ->
        for ((status, canTryAgain) in listOf(HttpStatusCode.ServiceUnavailable to true, HttpStatusCode.TooManyRequests to true, HttpStatusCode.Forbidden to false)) {
            device.server.failsWith = status
            device.server.offline = true
            assertFailsWith<Exception> { device.open() }
            assertEquals(canTryAgain, device.window.olderFromServerFailure?.canTryAgain, "$status")
        }
    }

    @Test
    fun aMessageFromAClockAheadIsFoundWhenTheChatFirstAsks() = listOf(true, false).forEach { isWeb ->
        onDevice(Server(3)) { device ->
            val server = device.server
            val lastRead = 10 * STEP
            // It came a second before what the sync reaches back to, and says it was sent well after that.
            val ahead = server.add(at = lastRead + 60_000, arrived = lastRead - 1_000)
            val newest = server.add(at = lastRead + 120_000, arrived = lastRead + 30_000)
            if (isWeb) sync(device, startingPoint = lastRead) else sync(device, startingPoint = null, atMost = 1)

            device.stream.loadConversation(conversationId)
            assertEquals(listOf(newest.id), device.window.messages.map { it.id })
            device.stream.fillWindow(conversationId)

            assertEquals(server.messages.map { it.id }, device.window.messages.map { it.id }, "in its place, between the others: $ahead")
            assertEquals(1, server.asked.size, "the first page is asked for from further up, not one more")
        }
    }

    @Test
    fun moreThanAPageWithinThatDayIsReadUntilItsEnd() = onDevice(Server(100)) { device ->
        val server = device.server
        val since = after(100)
        val local = List(100) { server.add(at = since + (it + 1) * 60_000L) }
        val ahead = server.add(at = local[10].at + 1, arrived = since - 1)
        device.has(*local.toTypedArray(), completeSince = since)
        device.stream.loadConversation(conversationId)
        device.scrollUpToTheOldestHere()

        server.failAfter = 1
        assertFailsWith<Exception> { device.stream.loadOlderMessagesFromServer(conversationId) }
        assertEquals(from(since, 0), device.window.filledFrom)
        assertEquals(from(since, 0), ChatFilledFrom.of(device.app.dbm, conversationId), "not past that day yet: the next time starts over")

        server.failAfter = Int.MAX_VALUE
        device.stream.loadOlderMessagesFromServer(conversationId)
        assertEquals(listOf(QueryBatchCursor(paging = from(since + DAY, 0))), server.cursors().filterNotNull().filter { it.paging?.row == 0L }.distinct())
        assertEquals(4, server.asked.size)
        assertTrue(device.window.messages.any { it.id == ahead.id })
        // Two pages of 75: 101 of that day, 49 before it.
        assertEquals(150, device.window.messages.size)
        assertEquals(from(server.messages[51].at, 52), device.window.filledFrom)

        device.stream.loadOlderMessagesFromServer(conversationId)
        assertEquals(5, server.asked.size, "from then on a page is a request")
    }

    @Test
    fun aWindowFromBeforeAFreshStartIsLoadedAgain() = onDevice(Server(100)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(80).toTypedArray(), completeSince = after(20))
        device.open()
        while (device.window.serverHasMoreOlder || device.window.hasOlderMessages) device.scrollUp()
        device.assertShows(messages)

        // Its last request was cut off, so it started over, by now with more in between than it brings.
        val later = List(3) { device.server.add(at = (150 + it) * STEP) }
        device.has(later.last(), completeSince = later.last().at - 500)
        runCurrent()
        device.app.syncEnds(brought = 1)

        assertEquals(listOf(later.last().id), device.window.messages.map { it.id })
        assertTrue(device.window.serverHasMoreOlder, "or the list says this is where the chat begins")
        device.stream.loadOlderMessagesFromServer(conversationId)
        assertEquals(device.server.messages.takeLast(page).map { it.id }, device.window.messages.map { it.id })
    }

    @Test
    fun pagingAWindowFromBeforeAFreshStartLoadsItAgainToo() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        for (scroll in listOf<suspend () -> Unit>({ device.stream.loadOlderMessages(conversationId) }, { device.stream.loadNewerMessages(conversationId) })) {
            device.has(*messages.toTypedArray(), completeSince = 0)
            device.stream.loadConversationAroundMessage(conversationId, messages[100].id)
            device.has(completeSince = after(190))

            scroll()

            device.assertShows(messages.takeLast(10))
            assertEquals(from(after(190), 0), device.window.filledFrom)
        }
    }

    @Test
    fun aWindowThatHoldsNothingFromBeforeAFreshStartOnlyLearnsOfIt() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = 0)
        device.stream.loadConversation(conversationId)
        device.has(completeSince = after(100))
        device.stream.loadOlderMessages(conversationId)
        device.assertShows(messages.takeLast(100))
        assertEquals(from(after(100), 0), device.window.filledFrom)
    }

    @Test
    fun openingAFullChatAgainForgetsAnEarlierFailure() = onDevice(Server(200)) { device ->
        device.has(completeSince = after(200))
        device.open()
        device.server.offline = true
        assertFailsWith<Exception> { device.scrollUp() }
        assertNotNull(device.window.olderFromServerFailure)

        device.stream.fillWindow(conversationId)
        assertNull(device.window.olderFromServerFailure)
        assertEquals(2, device.server.asked.size)
    }

    @Test
    fun aChatsFirstMessagesAreToldOfHoweverTheyAreLoadedAndOldOnesAreNot() = onDevice(Server(200)) { device ->
        val surfaced = mutableListOf<Uuid>()
        device.app.onSurfaced = { messages -> surfaced += messages.map { it.id } }
        device.has(device.server.messages.last(), completeSince = after(199))
        device.stream.loadConversation(conversationId)

        device.stream.loadOlderMessagesFromServer(conversationId)
        assertEquals(device.server.messages.takeLast(page + 1).map { it.id }.toSet(), surfaced.toSet())
        assertEquals(page + 1, surfaced.size)

        device.stream.loadOlderMessagesFromServer(conversationId)
        assertEquals(page + 1, surfaced.size)
    }

    /** A sync that brought [arrived] to a chat of this device, with none of them told of one by one. */
    private suspend fun TestScope.syncBrings(device: Device, arrived: List<Sent>) {
        arrived.forEach { device.app.commit(device.file(it)) }
        runCurrent()
        device.app.syncEnds(brought = arrived.size)
    }

    @Test
    fun moreThanAPageAfterALongTimeOfflineLeavesNoGap() = listOf(page, page + 1, 300).forEach { arrived ->
        onDevice(Server(200 + arrived)) { device ->
            val messages = device.server.messages
            device.has(*messages.take(200).toTypedArray(), completeSince = 0)
            device.stream.loadConversation(conversationId)

            syncBrings(device, messages.drop(200))

            device.assertShows(messages.drop(200 - page))
            assertFalse(device.window.hasNewerMessages)
            device.scrollUpToTheOldestHere()
            device.assertShows(messages.take(device.window.messages.size))
        }
    }

    @Test
    fun moreThanAChatHoldsIsReadFromTheNewestAgain() = onDevice(Server(501)) { device ->
        val messages = device.server.messages
        device.has(*messages.take(200).toTypedArray(), completeSince = 0)
        device.stream.loadConversation(conversationId)

        syncBrings(device, messages.drop(200))

        device.assertShows(messages.takeLast(page))
        device.stream.loadOlderMessages(conversationId)
        device.assertShows(messages.takeLast(2 * page))
    }

    /** Written while offline, after others that hadn't come yet. */
    @Test
    fun myOwnMessageFromThatTimeHidesNothingBeforeIt() = onDevice(Server(300)) { device ->
        val messages = device.server.messages
        val mine = messages[250]
        device.has(*messages.take(200).toTypedArray(), mine, completeSince = 0)
        device.stream.loadConversation(conversationId)

        syncBrings(device, messages.drop(200) - mine)

        device.assertShows(messages.drop(200 - page + 1))
    }

    @Test
    fun aChatThatHadNothingReachesAllThatCame() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(completeSince = 0)
        device.stream.loadConversation(conversationId)

        syncBrings(device, messages)

        device.assertShows(messages)
    }

    @Test
    fun aChatThatOnlyHadLiveMessagesHasNoGapEither() = onDevice(Server(160)) { device ->
        val messages = device.server.messages
        device.has(completeSince = 0)
        device.stream.loadConversation(conversationId)
        comesLive(device, messages.take(60))

        syncBrings(device, messages.drop(60))

        device.assertShows(messages)
    }

    @Test
    fun aChatThatHadNothingGoesOnUpFromWhatCame() = onDevice(Server(300)) { device ->
        val messages = device.server.messages
        device.has(completeSince = after(100))
        device.stream.loadConversation(conversationId)

        syncBrings(device, messages.drop(100))
        device.assertShows(messages.drop(100))

        device.scrollUp()
        device.assertShows(messages.drop(100 - page))
    }

    @Test
    fun whatAFailedJumpFetchedDoesntCostTheChatItsPlace() = onDevice(Server(1301)) { device ->
        val messages = device.server.messages
        device.has(*messages.subList(1150, 1300).toTypedArray(), completeSince = after(1150))
        device.stream.loadConversation(conversationId)
        device.scrollUpToTheOldestHere()
        device.server.failAfter = 1
        assertFailsWith<Exception> { device.stream.fetchAround(conversationId, messages[0].id) }

        syncBrings(device, messages.takeLast(1))

        device.assertShows(messages.drop(1150))
        assertTrue(device.window.hasOlderMessages)
    }

    /** Sent while its sender was offline, before all that this device has. */
    @Test
    fun aLateMessageFromBeforeAShortChatIsShown() = onDevice(Server(10)) { device ->
        val messages = device.server.messages
        device.has(*messages.drop(1).toTypedArray(), completeSince = 0)
        device.stream.loadConversation(conversationId)
        syncBrings(device, messages.take(1))
        device.assertShows(messages)
    }

    @Test
    fun anOldMessageAReactionBroughtInDoesntCostTheChatItsPlace() = onDevice(Server(901)) { device ->
        val messages = device.server.messages
        device.has(*messages.take(900).toTypedArray(), completeSince = 0)
        device.stream.loadConversation(conversationId)
        device.stream.loadOlderMessages(conversationId)
        comesLive(device, messages.subList(5, 6))

        syncBrings(device, messages.takeLast(1))

        device.assertShows(messages.subList(5, 6), messages.takeLast(2 * page + 1))
    }

    private suspend fun TestScope.comesLive(device: Device, arrived: List<Sent>) {
        val surfaced = CompletableDeferred<Unit>()
        val files = arrived.map { device.file(it) }
        files.forEach { device.app.commit(it) }
        device.app.onSurfaced = { if (it.size == files.size) surfaced.complete(Unit) }
        runCurrent()
        device.app.eventBus.emit(BackendEvent.DataEvent.BatchReceived(ChatMessageStreamTestFixture.chatDriveId, files))
        surfaced.await()
    }

    @Test
    fun aChatScrolledFarUpGetsNothingInTheMiddle() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.take(300).toTypedArray(), completeSince = 0)
        device.stream.loadConversationAroundMessage(conversationId, messages[100].id)
        val before = device.window

        syncBrings(device, messages.drop(300))

        assertEquals(before.messages.map { it.id }, device.window.messages.map { it.id })
        while (device.window.hasNewerMessages) device.stream.loadNewerMessages(conversationId)
        assertEquals(messages.last().id, device.window.messages.last().id)
    }
}
