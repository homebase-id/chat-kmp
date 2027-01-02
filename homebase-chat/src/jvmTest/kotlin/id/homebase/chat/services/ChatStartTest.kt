@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.chat.services

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.LocalAppMetadata
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.MainIndexMetaHelpers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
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

    @Test
    fun theStartMovesWithTheDatabaseBothWays() = onDevice(Server(10)) { device ->
        val messages = device.server.messages
        device.has(*messages.drop(2).toTypedArray(), completeSince = everything)
        device.open()
        device.assertShows(messages.drop(2))

        comesLive(device, listOf(device.deleted(messages[2])))
        device.assertShows(messages.drop(3))
        comesLive(device, listOf(device.file(messages[1])))
        device.assertShows(messages.drop(1))

        device.app.commit(device.file(messages[0]))
        device.app.syncEnds()
        device.assertShows(messages)
    }

    /** Nothing tells of a page that is saved: the screen learns of it with the window. */
    @Test
    fun whatAPageFromOurServerBringsShowsAtOnce() = onDevice(Server(400)) { device ->
        val messages = device.server.messages
        device.has(*messages.takeLast(page).toTypedArray(), completeSince = after(400 - page))
        device.open()
        device.assertShows(messages.takeLast(page))
        device.scrollUp()
        device.assertShows(messages.takeLast(2 * page))

        assertEquals(AroundMessage.Shown, device.stream.fetchAround(conversationId, messages[50].id))

        assertFalse(device.stream.reloadIfNothingShows(conversationId, device.app.onScreen()))
        device.assertShows(messages.subList(50 - page / 2, 51 + page / 2))
    }

    @Test
    fun aSyncLeavesAChatWithHundredsOfDeletedMessagesWhereItIs() = onDevice(Server(701)) { device ->
        val messages = device.server.messages
        device.hasDeleted(messages.take(600))
        device.has(*messages.subList(600, 700).toTypedArray(), completeSince = everything)
        device.open()
        device.scrollUpToTheOldestHere()
        device.assertShows(messages.subList(600, 700))

        device.app.commit(device.file(messages.last()))
        runCurrent()
        device.app.syncEnds()

        device.assertShows(messages.drop(600))
    }

    @Test
    fun olderMessagesOfTheSameMillisecondAreStillToCome() = onDevice(Server(100) { STEP }) { device ->
        device.has(*device.server.messages.toTypedArray(), completeSince = everything)
        device.open()
        assertEquals(page, device.shown().size)
        assertTrue(device.app.onScreen().showsOlder)
    }

    @Test
    fun aPinnedMessageGoesWithTheChatAlsoWhenASyncClearsIt() = onDevice(Server(10)) { device ->
        val messages = device.server.messages
        val pinned = device.file(messages[5]).let {
            it.copy(fileMetadata = it.fileMetadata.copy(localAppData = LocalAppMetadata(tags = listOf(ChatProtocol.MessagePinnedTag))))
        }
        MainIndexMetaHelpers.HomebaseFileProcessor(device.app.dbm)
            .baseUpsertEntryZapZap(ChatMessageStreamTestFixture.testIdentityId, ChatMessageStreamTestFixture.chatDriveId, listOf(pinned), cursor = null)
        device.has(*(messages - messages[5]).toTypedArray(), completeSince = everything)
        device.open()
        val bar = device.stream.observePinnedMessages(conversationId)
        assertEquals(listOf(messages[5].id), bar.first { it.isNotEmpty() }.map { it.id })

        MainIndexMetaHelpers.HomebaseFileProcessor(device.app.dbm)
            .baseUpsertEntryZapZap(ChatMessageStreamTestFixture.testIdentityId, ChatMessageStreamTestFixture.chatDriveId, messages.map { device.deleted(it) }, cursor = null)
        runCurrent()
        device.app.syncEnds()

        bar.first { it.isEmpty() }
    }

    @Test
    fun aMessageDeletedElsewhereWhileOfflineShowsOnce() = onDevice(Server(10)) { device ->
        val messages = device.server.messages
        device.has(*messages.toTypedArray(), completeSince = everything)
        device.open()
        device.hasDeleted(listOf(messages[5]))
        runCurrent()
        device.app.syncEnds()
        device.assertShows(messages)
        assertEquals(listOf(messages[5].at), device.shown().filter { it.isDeleted }.map { it.sqlUserDate.toEpochMilliseconds() })
    }

    /** Sent while its sender was offline, it moves the start back to before the deleted ones. */
    @Test
    fun aLateMessageBringsNoTextOfADeletedOneBack() = onDevice(Server(10)) { device ->
        val messages = device.server.messages
        device.has(*messages.drop(1).toTypedArray(), completeSince = everything)
        device.open()
        val deleted = messages.subList(1, 5)
        device.hasDeleted(deleted)
        runCurrent()
        device.app.syncEnds()
        device.assertShows(messages.drop(5))

        comesLive(device, listOf(device.file(messages[0])))

        val shown = device.shown()
        assertEquals(messages[0].id, shown.first().id)
        assertEquals(emptyList(), shown.filter { !it.isDeleted && it.sqlUserDate.toEpochMilliseconds() in deleted.map(Sent::at) }.map { it.content })
    }

    @Test
    fun aMessageBelowThousandsOfDeletedOnesIsFetchedDownToAtOnce() = onDevice(Server(3000)) { device ->
        val messages = device.server.messages
        device.server.deleted += messages.take(2995) - messages[10]
        device.has(completeSince = after(3000))
        device.open()
        assertEquals(listOf(page, 1, 1000, 1000, 1000), device.server.asked.map { it.resultOptionsRequest.maxRecords })
        device.assertShows(messages.takeLast(page))
        device.scrollUpToTheOldestHere()
        assertEquals(messages[10].id, device.shown().first().id)
        assertEquals(5, device.server.asked.size)
    }

    @Test
    fun aReloadThatFailsIsTriedAgainLater() = runTest {
        var isBroken = false
        val app = breakable { isBroken && "idx_chatmessage_convid_userDate" in it }
        val files = List(100) { app.buildMessageFile((it + 1) * 1_000L) }
        files.forEach { app.commit(it) }
        app.screen
        app.stream.loadConversationAroundMessage(conversationId, files[10].uniqueId())
        files.forEach { app.commit(app.deleted(it)) }
        app.eventBus.emit(BackendEvent.DataEvent.BatchReceived(ChatMessageStreamTestFixture.chatDriveId, files.map { app.deleted(it) }))

        isBroken = true
        assertFalse(app.stream.reloadIfNothingShows(conversationId, app.onScreen()))
        isBroken = false
        assertTrue(app.stream.reloadIfNothingShows(conversationId, app.onScreen()))
        app.close()
    }

    private suspend fun TestScope.breakable(breaks: (sql: String) -> Boolean) = ChatMessageStreamTestFixture.build(this) { inner ->
        object : SqlDriver by inner {
            override fun <R> executeQuery(
                identifier: Int?, sql: String, mapper: (SqlCursor) -> QueryResult<R>, parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?,
            ): QueryResult<R> {
                if (breaks(sql)) throw IllegalStateException("database is closed")
                return inner.executeQuery(identifier, sql, mapper, parameters, binders)
            }
        }
    }

    @Test
    fun aStartThatCantBeReadLeavesTheLastOne() = runTest {
        var isBroken = false
        val app = breakable { isBroken && "ORDER BY userDate\n" in it }
        suspend fun shows(vararg sentAt: Long) = withContext(Dispatchers.Default) {
            withTimeout(5_000) { app.screen.first { data -> (data as? ChatMessagesData.Messages)?.shown?.map { it.sqlUserDate.toEpochMilliseconds() } == sentAt.toList() } }
        }
        suspend fun arrives(sentAt: Long) {
            val file = app.buildMessageFile(sentAt)
            app.commit(file)
            app.eventBus.emit(BackendEvent.DataEvent.BatchReceived(ChatMessageStreamTestFixture.chatDriveId, listOf(file)))
        }
        app.commit(app.deleted(app.buildMessageFile(500)))
        app.seedMessage(1_000)
        app.screen
        app.stream.loadConversation(conversationId)
        shows(1_000)

        isBroken = true
        arrives(2_000)
        shows(1_000, 2_000)
        isBroken = false
        arrives(800)
        shows(800, 1_000, 2_000)
        app.close()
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
            suspend fun reloads() = device.stream.reloadIfNothingShows(conversationId, device.app.onScreen())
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
        device.open()
        device.scrollUpToTheOldestHere()

        device.assertShows(messages.drop(109))
        assertEquals(85, device.shown().count { it.isDeleted })
        assertFalse(device.startsHere())
        assertEquals(listOf(page, 1, 1000), device.server.asked.map { it.resultOptionsRequest.maxRecords })

        device.scrollUp()
        device.assertShows(messages.drop(109 - page))
    }

    private suspend fun Device.startsHere() = app.onScreen().let { !it.showsOlder && !it.window.serverHasMoreOlder }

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
