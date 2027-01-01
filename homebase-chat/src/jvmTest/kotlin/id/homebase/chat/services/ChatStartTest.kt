@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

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
            assertTrue(it.startsHere())
        }
        assertEquals(emptyList(), device.server.asked)
    }

    @Test
    fun aClearedChatIsEmpty() = onDevice(Server(200)) { device ->
        device.hasDeleted(device.server.messages)
        device.has(completeSince = everything)
        device.open()
        device.assertShows()
        assertTrue(device.startsHere())
    }

    @Test
    fun aMessageDeletedAfterOneThatIsntKeepsItsLine() = onDevice(Server(10)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.hasDeleted(messages.subList(0, 3) + messages.subList(5, 7) + messages.last())
        device.open()
        device.assertShows(messages.drop(3))
        assertEquals(listOf(2, 3, 6), device.shown().mapIndexedNotNull { at, it -> at.takeIf { _ -> it.isDeleted } })
    }

    @Test
    fun clearingAnOpenChatEmptiesItBatchByBatch() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.open()
        device.scrollUp()
        device.assertShows(messages.takeLast(2 * page))

        comesLive(device, messages.subList(160, 200).map { device.deleted(it) })
        device.assertShows(messages.takeLast(2 * page))
        comesLive(device, messages.subList(0, 120).map { device.deleted(it) })
        device.assertShows(messages.drop(120))
        assertTrue(device.startsHere())
        comesLive(device, messages.subList(120, 160).map { device.deleted(it) })
        device.assertShows()
        assertTrue(device.startsHere())

        val new = device.server.add(at = 201 * STEP)
        comesLive(device, listOf(device.file(new)))
        device.assertShows(listOf(new))
    }

    @Test
    fun clearingAnOpenGroupEndsWithAStatusMessage() = onDevice(Server(10)) { device ->
        val messages = device.server.messages
        val joined = messages[4]
        device.app.commit(device.file(joined).asStatus())
        device.has(*(messages - joined).toTypedArray(), completeSince = everything)
        device.open()
        device.assertShows(messages)

        comesLive(device, (messages - joined).map { device.deleted(it) })
        val elsewhere = device.app.buildMessageFile(STEP, groupId = Uuid.random())
        comesLive(device, listOf(device.deleted(joined), elsewhere), surfacing = 1)

        device.assertShows()
        assertTrue(device.startsHere())
    }

    @Test
    fun deletingTheFirstMessageOfAChatWithNewerOnesKeepsYourPlace() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.stream.loadConversationAroundMessage(conversationId, messages[10].id)
        comesLive(device, listOf(device.deleted(messages[0])))

        device.stream.loadNewerMessages(conversationId)

        assertTrue(device.stream.isMessageInWindow(conversationId, messages[10].id))
    }

    /** The screen collects it beside the window: it has to move by itself, both ways. */
    @Test
    fun theStartMovesWithTheDatabase() = onDevice(Server(10)) { device ->
        val messages = device.server.messages
        val joined = messages[4]
        device.app.commit(device.file(joined).asStatus())
        device.has(*messages.drop(2).filter { it != joined }.toTypedArray(), completeSince = everything)
        val starts = Channel<Long>(Channel.UNLIMITED)
        backgroundScope.launch(Dispatchers.Default) { device.stream.startsAt(conversationId).collect { starts.send(it.toEpochMilliseconds()) } }
        suspend fun push(vararg files: HomebaseFile) {
            files.forEach { device.app.commit(it) }
            device.app.eventBus.emit(BackendEvent.DataEvent.BatchReceived(ChatMessageStreamTestFixture.chatDriveId, files.toList()))
        }
        assertEquals(messages[2].at, starts.receive())

        push(*messages.drop(2).filter { it != joined }.map { device.deleted(it) }.toTypedArray())
        assertEquals(joined.at, starts.receive())
        push(device.deleted(joined))
        assertEquals(Instant.fromEpochMilliseconds(Long.MAX_VALUE).toEpochMilliseconds(), starts.receive())
        push(device.file(messages[1]))
        assertEquals(messages[1].at, starts.receive())

        device.app.commit(device.file(messages[0]))
        device.app.syncEnds()
        assertEquals(messages[0].at, starts.receive())
    }

    @Test
    fun deletedMessagesFromFurtherUpLeaveTheOpenChatAsItIs() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.open()

        comesLive(device, messages.take(100).map { device.deleted(it) })

        device.assertShows(messages.takeLast(page))
        assertTrue(device.window.hasOlderMessages)
        device.scrollUp()
        device.assertShows(messages.drop(100))
        assertTrue(device.startsHere())
    }

    @Test
    fun deletingTheFirstMessageLeavesTheRestWhereItIs() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.hasDeleted(messages.subList(1, 3))
        device.open()
        device.scrollUpToTheOldestHere()
        device.assertShows(messages)

        comesLive(device, listOf(device.deleted(messages[0])))

        device.assertShows(messages.drop(3))
        assertTrue(device.startsHere())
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
        assertTrue(device.startsHere())
    }

    @Test
    fun scrollingDownInAChatClearedMeanwhileBringsNoneOfItsMessages() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.stream.loadConversationAroundMessage(conversationId, messages[50].id)
        device.hasDeleted(messages)
        device.stream.loadNewerMessages(conversationId)
        device.assertShows()
        assertTrue(device.startsHere())
    }

    @Test
    fun aChatClearedWhileScrolledFarUpGoesToItsNewestOnce() = listOf(0, 1).forEach { written ->
        onDevice(Server(200)) { device ->
            val messages = device.server.messages
            suspend fun reloads() = device.stream.reloadIfNothingShows(conversationId, device.window, device.startsAt())
            device.has(*messages.toTypedArray(), completeSince = everything)
            device.stream.loadConversationAroundMessage(conversationId, messages[50].id)
            assertFalse(reloads())

            comesLive(device, messages.map { device.deleted(it) })
            val new = List(written) { device.server.add(at = (201 + it) * STEP) }
            if (new.isNotEmpty()) comesLive(device, new.map { device.file(it) })
            device.assertShows()

            assertTrue(reloads())
            device.assertShows(new)
            assertFalse(device.window.hasNewerMessages)
            assertFalse(reloads(), "also when there is nothing to show")

            val next = device.server.add(at = 210 * STEP)
            comesLive(device, listOf(device.file(next)))
            device.assertShows(new, listOf(next))
        }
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
    fun aJumpToAMessageIJustDeletedShowsItsLine() = onDevice(Server(10)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.hasDeleted(messages.take(2))
        val mine = device.deleted(messages[5]).let { it.copy(fileMetadata = it.fileMetadata.copy(appData = it.fileMetadata.appData.copy(uniqueId = messages[5].id))) }
        device.app.commit(mine)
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
                assertTrue(it.startsHere())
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
        assertTrue(device.startsHere())
    }

    @Test
    fun linesShowOnceAnOlderMessageThatIsntDeletedArrives() = onDevice(Server(200)) { device ->
        val messages = device.server.messages
        device.server.deleted += messages.subList(110, 195)
        device.has(completeSince = after(200))
        device.stream.loadConversation(conversationId)
        device.scrollUp()
        device.assertShows(messages.takeLast(5))
        assertFalse(device.startsHere())

        device.scrollUp()
        device.scrollUpToTheOldestHere()

        device.assertShows(messages.takeLast(2 * page))
        assertEquals(85, device.shown().count { it.isDeleted })
        assertEquals(listOf(page, 1, page), device.server.asked.map { it.resultOptionsRequest.maxRecords })
    }

    private suspend fun Device.startsHere() = !window.showsOlder(startsAt()) && !window.serverHasMoreOlder

    private suspend fun Device.deleted(sent: Sent): HomebaseFile = app.deleted(
        app.dbm.driveMainIndex.selectHomebaseFileByUnique(ChatMessageStreamTestFixture.testIdentityId, ChatMessageStreamTestFixture.chatDriveId, sent.id)
            ?: file(sent),
    )

    private fun HomebaseFile.asStatus() = copy(
        fileMetadata = fileMetadata.copy(
            appData = fileMetadata.appData.copy(
                dataType = ChatProtocol.ChatStatusMessageDataType,
                content = OdinSystemSerializer.serialize(StatusMessageData(statusMessage = StatusMessage.entries.first())),
            ),
        ),
    )

    private suspend fun Device.hasDeleted(messages: List<Sent>) {
        server.deleted += messages
        messages.forEach { app.commit(deleted(it)) }
    }
}
