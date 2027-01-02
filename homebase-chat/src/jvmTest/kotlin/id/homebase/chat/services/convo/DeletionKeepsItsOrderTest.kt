package id.homebase.chat.services.convo

import id.homebase.api.client.ServerException
import id.homebase.api.client.StorageFullException
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.files.DeleteFilesByGroupIdOutboxRequest
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OutboxSerializer
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.sync.database.OutboxUploader
import id.homebase.chat.data.ConversationState
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.FakeMessageLookup
import id.homebase.chat.services.XorIdUtil
import id.homebase.chat.services.testChatMessageSenderService
import id.homebase.chat.services.testConversation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** What is written in a chat after its messages were deleted is not deleted with them, however late our server hears of it all. */
class DeletionKeepsItsOrderTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")
    private val bob = OdinId("bob.test")
    private val chat = XorIdUtil.getNewXorId(me.domainName, alice.domainName)
    private val otherChat = XorIdUtil.getNewXorId(me.domainName, bob.domainName)
    private val deletion = OutboxSync.groupDeletionKey(chat)

    /** Our own server: as the real one, it deletes every message of the chat it has when the request runs, and tells the app of each change. */
    private class Server : OutboxUploader {
        lateinit var app: ConversationListHarness
        val messages = ConcurrentHashMap<Uuid, Uuid>()
        val status = ConcurrentHashMap<Uuid, ArchivalStatus>()
        val sentToOthers = ConcurrentLinkedQueue<Uuid>()

        /** Called with the type of each request, before it is carried out. */
        var before: suspend (Long) -> Unit = {}

        override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
            before(outboxRecord.uploadType)
            val id = outboxRecord.uniqueId
            when (outboxRecord.uploadType) {
                DriveOutboxUploader.UploadNewFile -> {
                    val file = outboxRecord.asUploadFileRequest().metadata.appData
                    if (file.fileType == ChatProtocol.MessageFileType) messages[id] = file.groupId!! else status[id] = ArchivalStatus.None
                    sentToOthers += id
                    app.arrives(app.fileWith(id, ArchivalStatus.None))
                }
                DriveOutboxUploader.UpdateFile -> {
                    val now = outboxRecord.asUpdateFileRequestOrNull()!!.metadata.appData.archivalStatus ?: ArchivalStatus.None
                    status[id] = now
                    app.arrives(app.fileWith(id, now))
                }
                DriveOutboxUploader.DeleteFilesByGroupId -> {
                    val chats = OutboxSerializer.decode<DeleteFilesByGroupIdOutboxRequest>(outboxRecord).groupIds
                    for (message in messages.filterValues { it in chats }.keys) {
                        messages -= message
                        app.arrives(app.fileWith(message, ArchivalStatus.None).copy(fileState = FileState.Deleted))
                    }
                }
            }
        }
    }

    private val server = Server()

    private fun withTheChat(isOnlyHere: Boolean = false, test: suspend ConversationListHarness.() -> Unit) = conversationList(me, server = server) {
        server.app = this
        for ((id, person) in listOf(chat to alice, otherChat to bob)) {
            if (isOnlyHere && id == chat) {
                fixture.optimisticWriter.writeLocalOnlyConversationPlaceholder(fixture.chatDriveId, id, listOf(me, person), isGroup = false, title = "")
            } else {
                fixture.seedOneOnOne(other = person.domainName, conversationId = id)
            }
            fixture.conversations.register(testConversation(id, me.domainName, listOf(person.domainName)))
            stream.loadConversation(id)
        }
        test()
    }

    private suspend fun ConversationListHarness.has(text: String): HomebaseFile =
        textMessage(chat, text, System.currentTimeMillis() - 10_000, alice).also {
            arrives(it)
            server.messages[it.fileMetadata.appData.uniqueId!!] = chat
        }

    /** While nothing sends it: the message is stored here after it is queued, and our server answers with what is stored. */
    private suspend fun ConversationListHarness.writes(
        text: String,
        to: Uuid = chat,
        sender: ChatMessageSenderService = fixture.messageSender,
    ): Uuid = sender.sendNewMessage(Uuid.random(), to, text, previousMessageUniqueId = null, payloadBundle = null).uniqueId

    private suspend fun ConversationListHarness.deletesStartsAgainAndWritesTwo(): Array<Uuid> {
        service.deleteConversation(chat)
        service.oneOnOneConversationId(alice)
        return arrayOf(writes("one"), writes("two"))
    }

    private suspend fun ConversationListHarness.goesOnline() {
        fixture.outboxSync.setOnline(true)
        fixture.outboxSync.send()
    }

    private suspend fun ConversationListHarness.awaitSent() = withTimeout(5_000) {
        while (listOf(DELETION, CHAT_FILE, DriveOutboxUploader.UploadNewFile).any { rows(it).isNotEmpty() }) delay(5)
    }

    private suspend fun ConversationListHarness.awaitFailed(type: Long) = withTimeout(5_000) {
        while (rows(type).singleOrNull()?.checkOutCount != 1L) delay(5)
    }

    private suspend fun ConversationListHarness.rows(type: Long) = fixture.dbm.outbox.selectByDriveAndType(fixture.chatDriveId, type)

    /** What each of [ids] waits for of what is queued. */
    private suspend fun ConversationListHarness.waits(vararg ids: Uuid): List<Uuid?> = ids.map { id ->
        fixture.dbm.outbox.selectByDriveAndUnique(fixture.chatDriveId, id)!!.dependencyUniqueId?.takeIf { fixture.dbm.outbox.existsByUniqueId(it) }
    }

    private suspend fun ConversationListHarness.assertDeleted() {
        awaitList { it.row(chat)?.conversationState == ConversationState.Deleted }
        assertEquals(ArchivalStatus.Removed, server.status[chat])
        assertTrue(server.messages.none { it.value == chat })
    }

    private fun failing(type: Long): suspend (Long) -> Unit = { if (it == type) throw ServerException(500, null, null) }

    /** Goes online and sends it all, the deletion at its second try: [meanwhile] is between the two. */
    private suspend fun ConversationListHarness.sendsTheDeletionTwice(meanwhile: suspend () -> Unit = {}) {
        server.before = failing(DELETION)
        goesOnline()
        awaitFailed(DELETION)
        meanwhile()
        server.before = {}
        rows(DELETION).forEach { fixture.outboxSync.runNow(it.driveId, it.uniqueId) }
        awaitSent()
    }

    private suspend fun ConversationListHarness.assertHasOnly(vararg written: Uuid, lastText: String) {
        suspend fun check() {
            assertEquals(written.toSet(), server.messages.filterValues { it == chat }.keys)
            assertTrue(server.status[chat] != ArchivalStatus.Removed)
            assertEquals(ConversationState.Active, stream.getConversationById(chat)?.conversationState)
            assertEquals(lastText, stream.getConversationById(chat)?.lastMessage?.text)
            written.forEach { assertEquals(FileState.Active, fixture.getConversationFile(it)?.fileState) }
        }
        takesInWhatCame()
        check()
        restarts()
        check()
        assertEquals(written.toList(), server.sentToOthers.filter { it in written })
    }

    @Test
    fun startedAgainOfflineItKeepsWhatIsWrittenThen() = withTheChat {
        val old = has("old")
        writes("mine")
        goesOnline()
        awaitSent()
        fixture.outboxSync.setOnline(false)
        val new = deletesStartsAgainAndWritesTwo()
        goesOnline()
        awaitSent()
        assertHasOnly(*new, lastText = "two")
        assertEquals(FileState.Deleted, fixture.getConversationFile(old.fileMetadata.appData.uniqueId!!)?.fileState)
    }

    @Test
    fun aDeletionThatFailsAtFirstTakesNothingWrittenSince() = withTheChat {
        has("old")
        val new = deletesStartsAgainAndWritesTwo()
        sendsTheDeletionTwice()
        assertHasOnly(*new, lastText = "two")
    }

    @Test
    fun startedAgainWhileTheDeletionIsUnderWayItKeepsWhatIsWrittenThen() = withTheChat {
        has("old")
        val underWay = CompletableDeferred<Unit>()
        val goesOn = CompletableDeferred<Unit>()
        server.before = {
            if (it == DELETION) {
                underWay.complete(Unit)
                goesOn.await()
            }
        }
        service.deleteConversation(chat)
        goesOnline()
        withTimeout(5_000) { underWay.await() }
        service.oneOnOneConversationId(alice)
        val new = arrayOf(writes("one"), writes("two"))
        goesOn.complete(Unit)
        awaitSent()
        assertHasOnly(*new, lastText = "two")
    }

    @Test
    fun startedAgainWhenOnlyItsFileIsLeftToSendItStays() = withTheChat {
        has("old")
        server.before = failing(CHAT_FILE)
        service.deleteConversation(chat)
        goesOnline()
        awaitFailed(CHAT_FILE)
        assertTrue(rows(DELETION).isEmpty())
        fixture.outboxSync.setOnline(false)
        server.before = {}
        service.oneOnOneConversationId(alice)
        val new = writes("new")
        goesOnline()
        awaitSent()
        assertHasOnly(new, lastText = "new")
    }

    @Test
    fun notStartedAgainItIsDeletedAndHoldsNoOtherChatBack() = withTheChat {
        has("old")
        service.deleteConversation(chat)
        val elsewhere = writes("to bob", otherChat)
        sendsTheDeletionTwice { withTimeout(5_000) { while (!server.messages.containsKey(elsewhere)) delay(5) } }
        assertDeleted()
        assertEquals(setOf(elsewhere), server.messages.keys.toSet())
    }

    @Test
    fun whatIsWrittenAfterClearingStays() = withTheChat {
        writes("mine")
        goesOnline()
        awaitSent()
        fixture.outboxSync.setOnline(false)
        service.clearConversation(chat)
        val new = arrayOf(writes("one"), writes("two"))
        goesOnline()
        awaitSent()
        assertHasOnly(*new, lastText = "two")
    }

    @Test
    fun whatIsWrittenAfterClearingAndARestartStays() = withTheChat {
        has("old")
        service.clearConversation(chat)
        val restarted = testChatMessageSenderService(
            scope, fixture.outboxSync, fixture.optimisticWriter, fixture.credentialsManager, fixture.conversations, FakeMessageLookup(),
        )
        val new = writes("new", sender = restarted)
        sendsTheDeletionTwice()
        assertHasOnly(new, lastText = "new")
    }

    @Test
    fun whatWasWrittenBeforeClearingIsDeletedToo() = withTheChat {
        val before = writes("before")
        service.clearConversation(chat)
        val new = writes("new")
        assertEquals(listOf(null, before, deletion), waits(before, deletion, new))
        goesOnline()
        awaitSent()
        assertHasOnly(new, lastText = "new")
    }

    @Test
    fun whatWasWrittenBetweenTwoClearingsIsDeletedToo() = withTheChat {
        has("old")
        service.clearConversation(chat)
        val one = writes("one")
        val two = writes("two")
        service.clearConversation(chat)
        val new = writes("new")
        assertEquals(listOf(null, one, two, deletion), waits(one, two, deletion, new))
        goesOnline()
        awaitSent()
        assertHasOnly(new, lastText = "new")
    }

    @Test
    fun clearedAndThenDeletedItLeavesNothing() = withTheChat {
        val before = writes("before")
        service.clearConversation(chat)
        val between = writes("between")
        service.deleteConversation(chat)
        assertEquals(listOf(null, null, between, deletion), waits(before, between, deletion, chat))
        goesOnline()
        awaitSent()
        assertDeleted()
    }

    @Test
    fun whatWasWrittenBetweenTwoDeletionsIsDeletedToo() = withTheChat {
        has("old")
        val (one, two) = deletesStartsAgainAndWritesTwo()
        service.deleteConversation(chat)
        assertEquals(listOf(null, one, two, deletion), waits(one, two, deletion, chat))
        goesOnline()
        awaitSent()
        assertDeleted()
    }

    @Test
    fun startedAgainAndClearedItKeepsOnlyWhatIsWrittenThen() = withTheChat {
        has("old")
        val (one, two) = deletesStartsAgainAndWritesTwo()
        service.clearConversation(chat)
        val new = writes("new")
        assertEquals(listOf(null, chat, one, two, deletion), waits(chat, one, two, deletion, new))
        goesOnline()
        awaitSent()
        assertHasOnly(new, lastText = "new")
    }

    /** Deleted before it was sent, the last message is no longer there to wait for. */
    @Test
    fun afterAMessageThatIsNeverSentTheNextStillWaits() = withTheChat {
        has("old")
        service.clearConversation(chat)
        fixture.outboxSync.cancelPending(fixture.chatDriveId, writes("never sent"))
        val new = writes("new")
        assertEquals(listOf<Uuid?>(deletion), waits(new))
        goesOnline()
        awaitSent()
        assertHasOnly(new, lastText = "new")
    }

    /** Deleting is how one makes room for it. */
    @Test
    fun aDeletionDoesNotWaitForWhatOurServerHasNoRoomFor() = withTheChat {
        has("old")
        val photo = writes("a photo")
        server.before = { if (it == DriveOutboxUploader.UploadNewFile) throw StorageFullException(retryAfter = null, problem = null) }
        goesOnline()
        withTimeout(5_000) { while (fixture.outboxSync.pendingRowSnapshot(fixture.chatDriveId, photo)?.lastError == null) delay(5) }
        service.deleteConversation(chat)
        assertDeleted()
    }

    /** The other person would get the message of a chat they don't have. */
    @Test
    fun clearedBeforeItWasSentItsFileStillGoesBeforeTheMessage() = withTheChat {
        val carol = OdinId("carol.test")
        val started = service.oneOnOneConversationId(carol)
        fixture.conversations.register(testConversation(started, me.domainName, listOf(carol.domainName)))
        service.clearConversation(started)
        val new = writes("hi", started)
        val itsDeletion = OutboxSync.groupDeletionKey(started)
        assertEquals(
            listOf(itsDeletion to null, started to itsDeletion, new to started),
            fixture.drainOutboxInDependencyOrder().map { it.uniqueId to it.dependencyUniqueId },
        )
    }

    @Test
    fun clearedAndDeletedTwiceItsMessagesAreDeletedOnce() = withTheChat {
        has("old")
        val before = writes("before")
        service.clearConversation(chat)
        service.deleteConversation(chat)
        service.deleteConversation(chat)
        assertEquals(listOf(null, before, deletion), waits(before, deletion, chat))
        assertEquals(1, rows(DELETION).size)
        goesOnline()
        awaitSent()
        assertDeleted()
    }

    /** Our server has no file of it, so that starting it again makes one. */
    @Test
    fun oneOnlyThisDeviceHadKeepsWhatIsWrittenThen() = withTheChat(isOnlyHere = true) {
        has("old")
        val new = deletesStartsAgainAndWritesTwo()
        sendsTheDeletionTwice()
        assertHasOnly(*new, lastText = "two")
    }

    /** Deleted a second time while the file here still has the first deletion, and then the other person writes. */
    @Test
    fun broughtBackBeforeTheDeletionIsSentItKeepsWhatIsWrittenThen() = withTheChat {
        arrives(fileWith(chat, ArchivalStatus.Removed))
        service.deleteConversation(chat)
        service.bringBackConversation(chat, alice, fixture.getConversationFile(chat)!!.awaySince())
        val new = writes("new")
        sendsTheDeletionTwice()
        assertHasOnly(new, lastText = "new")
    }

    private companion object {
        const val DELETION = DriveOutboxUploader.DeleteFilesByGroupId
        const val CHAT_FILE = DriveOutboxUploader.UpdateFile
    }
}
