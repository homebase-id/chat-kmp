@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.time.UnixTimeUtc
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi

/** A chat starts at its oldest message that isn't deleted, such as the first one written after the whole chat was deleted. */
internal class ChatStartTest : ChatOnDeviceTest() {

    private val everything = 0L

    @Test
    fun aDeletedChatThatIsBackShowsOnlyWhatWasWrittenSince() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.hasDeleted(messages.take(198))
        device.has(*messages.takeLast(2).toTypedArray(), completeSince = everything)

        for (it in listOf(device, device.restarted())) {
            it.open()
            it.assertShows(messages.takeLast(2))
            assertTrue(it.startsHere)
        }
        assertEquals(emptyList(), device.server.asked)
    }

    @Test
    fun aClearedChatIsEmpty() = onDevice(Server(200)) { device ->
        device.hasDeleted(device.server.messages)
        device.has(completeSince = everything)
        device.open()
        device.assertShows()
        assertTrue(device.startsHere)
    }

    @Test
    fun aMessageDeletedAfterOneThatIsntKeepsItsLine() = onDevice(Server(10)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.hasDeleted(messages.subList(0, 3) + messages.subList(5, 7) + messages.last())
        device.open()
        device.assertShows(messages.drop(3))
        assertEquals(listOf(2, 3, 6), device.window.messages.mapIndexedNotNull { at, it -> at.takeIf { _ -> it.isDeleted } })
    }

    @Test
    fun aStatusMessageIsWhereAGroupCanStart() = onDevice(Server(10)) { device ->
        val messages = device.server.messages
        device.hasDeleted(messages)
        val joined = device.server.add(at = 11 * STEP)
        device.app.commit(device.file(joined).ofType(ChatProtocol.ChatStatusMessageDataType))
        device.hasDeleted(listOf(device.server.add(at = 12 * STEP)))
        device.has(completeSince = everything)
        device.open()
        device.assertShows(device.server.messages.drop(10))
    }

    @Test
    fun clearingAnOpenChatEmptiesItBatchByBatch() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.open()
        device.scrollUp()
        device.assertShows(messages.takeLast(2 * page))

        batch(device, messages.subList(160, 200).map { device.deleted(it) })
        device.assertShows(messages.takeLast(2 * page))
        batch(device, messages.subList(0, 120).map { device.deleted(it) })
        device.assertShows(messages.drop(120))
        assertTrue(device.startsHere)
        batch(device, messages.subList(120, 160).map { device.deleted(it) })
        device.assertShows()
        assertTrue(device.startsHere)

        val new = device.server.add(at = 201 * STEP)
        batch(device, listOf(device.file(new)))
        device.assertShows(listOf(new))
    }

    @Test
    fun deletedMessagesFromFurtherUpLeaveTheOpenChatAsItIs() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.open()

        batch(device, messages.take(100).map { device.deleted(it) })

        device.assertShows(messages.takeLast(page))
        assertTrue(device.window.hasOlderMessages)
        device.scrollUp()
        device.assertShows(messages.drop(100))
        assertTrue(device.startsHere)
    }

    @Test
    fun deletingTheFirstMessageLeavesTheRestWhereItIs() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.hasDeleted(messages.subList(1, 3))
        device.open()
        device.scrollUpToTheOldestHere()
        device.assertShows(messages)

        batch(device, listOf(device.deleted(messages[0])))

        device.assertShows(messages.drop(3))
        assertTrue(device.startsHere)
    }

    @Test
    fun aSyncThatBringsTheDeletionEmptiesTheOpenChatToo() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.open()
        device.hasDeleted(messages)
        val new = device.server.add(at = 201 * STEP)
        device.has(new, completeSince = everything)
        runCurrent()

        device.app.syncEnds(brought = 201)

        device.assertShows(listOf(new))
        assertTrue(device.startsHere)
    }

    @Test
    fun scrollingDownInAChatClearedMeanwhileBringsNoneOfItsMessages() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.stream.loadConversationAroundMessage(conversationId, messages[50].id)
        device.hasDeleted(messages)
        device.stream.loadNewerMessages(conversationId)
        device.assertShows()
        assertTrue(device.startsHere)
    }

    @Test
    fun aJumpToAMessageFromBeforeTheStartSaysItIsGone() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.hasDeleted(messages.take(190))
        device.has(*messages.takeLast(10).toTypedArray(), completeSince = everything)
        device.open()

        assertFalse(device.stream.showAround(conversationId, messages[50].id))
        assertEquals(AroundMessage.NotHere, device.stream.fetchAround(conversationId, messages[50].id))
        device.assertShows(messages.takeLast(10))
        device.stream.loadConversationAroundMessage(conversationId, messages[50].id)
        device.assertShows(messages.takeLast(10))
        assertEquals(emptyList(), device.server.asked)
    }

    @Test
    fun aJumpToADeletedMessageAfterTheStartShowsItsLine() = onDevice(Server(10)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.hasDeleted(messages.take(2) + messages[5])
        assertEquals(AroundMessage.Shown, device.stream.fetchAround(conversationId, messages[5].id))
        device.assertShows(messages.drop(2))
    }

    @Test
    fun aFreshSignInAsksForOnePageOfADeletedChatAndWhetherThereIsMore() = listOf(0, 5).forEach { synced ->
        onDevice(Server(3000)) { device ->
            val messages = device.server.messages
            device.server.deleted += messages.take(2995)
            device.has(*messages.takeLast(synced).toTypedArray(), completeSince = after(3000 - synced))

            for (it in listOf(device, device.restarted())) {
                it.open()
                it.assertShows(messages.takeLast(5))
                assertTrue(it.startsHere)
                assertEquals(listOf(page, 1), it.server.asked.map { asked -> asked.resultOptionsRequest.maxRecords })
            }
        }
    }

    @Test
    fun withoutAnAnswerItIsAFailedLoad() = onDevice(Server(3000)) { device ->
        val messages = device.server.messages
        device.server.deleted += messages.take(2995)
        device.has(messages.last(), completeSince = after(2999))
        device.server.failAfter = 1

        assertFailsWith<Exception> { device.open() }
        assertNotNull(device.window.olderFromServerFailure)
        device.assertShows(messages.takeLast(1))
        assertEquals(2, device.server.asked.size)

        device.server.failAfter = Int.MAX_VALUE
        device.scrollUp()
        device.assertShows(messages.takeLast(5))
        assertTrue(device.startsHere)
    }

    @Test
    fun aDeletedMessageAtTheEndOfAPageIsNotWhereTheChatStarts() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.server.deleted += messages[200 - page]
        device.has(completeSince = after(200))
        device.stream.loadConversation(conversationId)
        device.scrollUp()
        device.assertShows(messages.takeLast(page - 1))
        assertFalse(device.startsHere)

        device.stream.fillWindow(conversationId)
        device.scrollUpToTheOldestHere()

        device.assertShows(messages.takeLast(2 * page))
        assertEquals(listOf(page, 1, page), device.server.asked.map { it.resultOptionsRequest.maxRecords })
    }

    @Test
    fun aJumpToAMessageOnlyOurServerStillHasAsDeletedSaysItIsGone() = onDevice(Server(3000)) { device ->
        device.server.deleted += device.server.messages.take(2995)
        device.has(completeSince = after(3000))
        device.open()
        assertEquals(AroundMessage.NotHere, device.stream.fetchAround(conversationId, device.server.messages[50].id))
        device.assertShows(device.server.messages.takeLast(5))
        assertEquals(2, device.server.asked.size)
    }

    @Test
    fun linesShowOnceAnOlderMessageThatIsntDeletedArrives() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.server.deleted += messages.subList(110, 195)
        device.has(completeSince = after(200))
        device.stream.loadConversation(conversationId)
        device.scrollUp()
        device.assertShows(messages.takeLast(5))

        device.scrollUp()
        device.scrollUpToTheOldestHere()

        device.assertShows(messages.takeLast(2 * page))
        assertEquals(85, device.window.messages.count { it.isDeleted })
    }

    private val Device.startsHere get() = !window.hasOlderMessages && !window.serverHasMoreOlder

    private fun Device.deleted(sent: Sent): HomebaseFile = file(sent).let {
        it.copy(fileState = FileState.Deleted, fileMetadata = it.fileMetadata.copy(updated = UnixTimeUtc(sent.at + 1)))
    }

    private fun HomebaseFile.ofType(dataType: Int) = copy(fileMetadata = fileMetadata.copy(appData = fileMetadata.appData.copy(dataType = dataType)))

    private suspend fun Device.hasDeleted(messages: List<Sent>) = messages.forEach { app.commit(deleted(it)) }

    private suspend fun TestScope.batch(device: Device, files: List<HomebaseFile>) {
        files.forEach { device.app.commit(it) }
        val surfaced = CompletableDeferred<Unit>()
        device.app.onSurfaced = { if (it.size == files.size) surfaced.complete(Unit) }
        runCurrent()
        device.app.eventBus.emit(BackendEvent.DataEvent.BatchReceived(ChatMessageStreamTestFixture.chatDriveId, files))
        surfaced.await()
    }
}
