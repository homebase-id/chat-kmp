package id.homebase.chat.services.convo

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.ServerException
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.files.DeleteFilesByGroupIdOutboxRequest
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OutboxSerializer
import id.homebase.api.sync.database.Outbox
import id.homebase.api.sync.database.OutboxUploader
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.FakeMessageLookup
import id.homebase.chat.services.MessageAppData
import id.homebase.chat.services.MessageLookup
import id.homebase.chat.services.XorIdUtil
import id.homebase.chat.services.testChatMessageSenderService
import id.homebase.chat.services.testConversation
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** What is written in a chat after its messages were deleted is not deleted with them, however late our server hears of it all. */
class DeletionKeepsItsOrderTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")
    private val bob = OdinId("bob.test")
    private val chat = XorIdUtil.getNewXorId(me.domainName, alice.domainName)
    private val otherChat = XorIdUtil.getNewXorId(me.domainName, bob.domainName)

    /** Our own server: as the real one, it deletes every message of the chat it has when the request runs, and tells the app of each change. */
    private class Server : OutboxUploader {
        lateinit var app: ConversationListHarness
        val messages = ConcurrentHashMap<Uuid, Uuid>()
        val status = ConcurrentHashMap<Uuid, ArchivalStatus>()
        val sentToOthers = ConcurrentLinkedQueue<Uuid>()

        /** Called with the type of each request, before and after it is carried out. */
        var before: suspend (Long) -> Unit = {}
        var after: suspend (Long) -> Unit = {}

        override suspend fun upload(outboxRecord: Outbox, eventBus: EventBus) {
            before(outboxRecord.uploadType)
            when (outboxRecord.uploadType) {
                DriveOutboxUploader.UploadNewFile -> outboxRecord.asUploadFileRequest().let { request ->
                    val id = outboxRecord.uniqueId
                    if (request.metadata.appData.fileType == ChatProtocol.MessageFileType) {
                        messages[id] = request.metadata.appData.groupId!!
                        sentToOthers += id
                    } else {
                        status[id] = ArchivalStatus.None
                    }
                    tell(id) { it.copy(fileMetadata = it.fileMetadata.copy(versionTag = Uuid.random())) }
                }
                DriveOutboxUploader.UpdateFile -> {
                    val now = outboxRecord.asUpdateFileRequestOrNull()!!.metadata.appData.archivalStatus ?: ArchivalStatus.None
                    status[outboxRecord.uniqueId] = now
                    tell(outboxRecord.uniqueId) { it.copy(fileMetadata = it.fileMetadata.copy(appData = it.fileMetadata.appData.copy(archivalStatus = now))) }
                }
                DriveOutboxUploader.DeleteFilesByGroupId -> {
                    val chats = outboxRecord.deletedGroups()
                    for (id in messages.filterValues { it in chats }.keys) {
                        messages -= id
                        tell(id) { it.copy(fileState = FileState.Deleted) }
                    }
                }
            }
            after(outboxRecord.uploadType)
        }

        private suspend fun tell(id: Uuid, change: (HomebaseFile) -> HomebaseFile) {
            val file = app.fixture.getConversationFile(id) ?: return
            app.arrives(change(file).let { it.copy(fileMetadata = it.fileMetadata.copy(updated = it.fileMetadata.updated.addMilliseconds(10))) })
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

    private suspend fun ConversationListHarness.has(text: String): Uuid {
        val message = textMessage(chat, text, System.currentTimeMillis() - 10_000, alice)
        arrives(message)
        return message.fileMetadata.appData.uniqueId!!.also { server.messages[it] = chat }
    }

    private suspend fun ConversationListHarness.writes(text: String, to: Uuid = chat): Uuid =
        fixture.messageSender.sendNewMessage(Uuid.random(), to, text, previousMessageUniqueId = null, payloadBundle = null).uniqueId

    private suspend fun ConversationListHarness.edits(id: Uuid, text: String) {
        val at = Clock.System.now()
        val shown = MessageUiModel(
            id = id, globalTransitId = null, fileId = Uuid.random(), conversationId = chat, content = "", userDate = at, modified = null,
            created = at, originalAuthor = me, sender = me, displayName = me.domainName, isDeleted = false, isPendingSend = true,
            versionTag = Uuid.random(), messageAppData = MessageAppData(), reactionPreview = null, previewThumbnail = null,
            payloads = persistentListOf(), keyHeader = KeyHeader.newRandom16(), hasMore = false, messageContent = null,
        )
        val lookup = object : MessageLookup by FakeMessageLookup().apply({ records += shown }) {
            override suspend fun getMessageFile(messageId: Uuid) = fixture.getConversationFile(messageId)
        }
        testChatMessageSenderService(scope, fixture.outboxSync, fixture.optimisticWriter, fixture.credentialsManager, fixture.conversations, lookup)
            .updateMessage(id, shown.versionTag, text)
    }

    private suspend fun ConversationListHarness.goesOnline() {
        fixture.outboxSync.setOnline(true)
        fixture.outboxSync.send()
    }

    private suspend fun ConversationListHarness.awaitSent() = withTimeout(5_000) {
        while (listOf(DELETION, CHAT_FILE, DriveOutboxUploader.UploadNewFile).any { rows(it).isNotEmpty() }) delay(5)
    }

    /** One that fails waits for its next turn, and everything else goes on. */
    private suspend fun ConversationListHarness.awaitFailed(type: Long) = withTimeout(5_000) {
        while (rows(type).single().checkOutCount == 0L) delay(5)
    }

    private suspend fun ConversationListHarness.rows(type: Long) = fixture.dbm.outbox.selectByDriveAndType(fixture.chatDriveId, type)

    private suspend fun ConversationListHarness.sendsAgain(type: Long) =
        rows(type).forEach { fixture.outboxSync.runNow(it.driveId, it.uniqueId) }

    private suspend fun ConversationListHarness.assertHasOnly(vararg written: Uuid, lastText: String) {
        takesInWhatCame()
        for (restarted in listOf(false, true)) {
            if (restarted) {
                stream.reset()
                stream.runInitialLoad(atStart = true)
            }
            assertEquals(written.toSet(), server.messages.filterValues { it == chat }.keys)
            assertTrue(server.status[chat] != ArchivalStatus.Removed)
            assertEquals(ConversationState.Active, stream.getConversationById(chat)?.conversationState)
            assertEquals(lastText, stream.getConversationById(chat)?.lastMessage?.text)
            written.forEach { assertEquals(FileState.Active, fixture.getConversationFile(it)?.fileState) }
        }
        val mine = written.filter { fixture.getConversationFile(it)?.fileMetadata?.senderOdinId != alice }
        assertEquals(mine, server.sentToOthers.filter { it in written })
    }

    private suspend fun ConversationListHarness.deletesStartsAgainAndWritesTwo(): Array<Uuid> {
        service.deleteConversation(chat)
        service.oneOnOneConversationId(alice)
        return arrayOf(writes("one"), writes("two"))
    }

    private fun failing(type: Long): suspend (Long) -> Unit = { if (it == type) throw ServerException(500, null, null) }

    @Test
    fun startedAgainOfflineItKeepsWhatIsWrittenThen() {
        for (iWroteLast in listOf(false, true)) withTheChat {
            val old = has("old")
            if (iWroteLast) {
                goesOnline()
                writes("mine")
                awaitSent()
                fixture.outboxSync.setOnline(false)
            }
            val new = deletesStartsAgainAndWritesTwo()
            goesOnline()
            awaitSent()
            assertHasOnly(*new, lastText = "two")
            assertEquals(FileState.Deleted, fixture.getConversationFile(old)?.fileState)
        }
    }

    @Test
    fun aDeletionThatFailsAtFirstTakesNothingWrittenSince() = withTheChat {
        has("old")
        server.before = failing(DELETION)
        val new = deletesStartsAgainAndWritesTwo()
        val elsewhere = writes("to bob", otherChat)
        goesOnline()
        awaitFailed(DELETION)
        withTimeout(5_000) { while (!server.messages.containsKey(elsewhere)) delay(5) }
        assertEquals(listOf(elsewhere), server.sentToOthers.toList())

        server.before = {}
        sendsAgain(DELETION)
        awaitSent()
        assertHasOnly(*new, lastText = "two")
    }

    @Test
    fun whatIsEditedWhileItWaitsGoesOnWaiting() = withTheChat {
        has("old")
        server.before = failing(DELETION)
        val new = deletesStartsAgainAndWritesTwo()
        edits(new.last(), "two, edited")
        edits(new.first(), "one, edited")
        goesOnline()
        awaitFailed(DELETION)
        server.before = {}
        sendsAgain(DELETION)
        awaitSent()
        assertHasOnly(*new, lastText = "two, edited")
    }

    @Test
    fun aDeletionThatIsRefusedHoldsNothingBack() = withTheChat {
        val old = has("old")
        server.before = { if (it == DELETION) throw NotFoundException() }
        val new = deletesStartsAgainAndWritesTwo()
        goesOnline()
        awaitSent()
        assertHasOnly(old, *new, lastText = "two")
    }

    /** The app starts the chat again while our server has the deletion, before it is carried out or with its answer on the way. */
    @Test
    fun startedAgainWhileTheDeletionIsUnderWayItKeepsWhatIsWrittenThen() {
        for (isCarriedOut in listOf(false, true)) withTheChat {
            has("old")
            val underWay = CompletableDeferred<Unit>()
            val goesOn = CompletableDeferred<Unit>()
            val stops: suspend (Long) -> Unit = {
                if (it == DELETION) {
                    underWay.complete(Unit)
                    goesOn.await()
                }
            }
            if (isCarriedOut) server.after = stops else server.before = stops
            fixture.outboxSync.setOnline(true)
            service.deleteConversation(chat)
            withTimeout(5_000) { underWay.await() }
            service.oneOnOneConversationId(alice)
            val new = arrayOf(writes("one"), writes("two"))
            goesOn.complete(Unit)
            awaitSent()
            assertHasOnly(*new, lastText = "two")
        }
    }

    @Test
    fun startedAgainWhenOnlyItsFileIsLeftToSendItStays() = withTheChat {
        has("old")
        server.before = failing(CHAT_FILE)
        service.deleteConversation(chat)
        goesOnline()
        awaitFailed(CHAT_FILE)
        assertTrue(rows(DELETION).isEmpty())
        server.before = {}
        service.oneOnOneConversationId(alice)
        val new = writes("new")
        awaitSent()
        assertHasOnly(new, lastText = "new")
    }

    @Test
    fun notStartedAgainItIsDeletedAndHoldsNoOtherChatBack() = withTheChat {
        has("old")
        server.before = failing(DELETION)
        service.deleteConversation(chat)
        val elsewhere = writes("to bob", otherChat)
        goesOnline()
        awaitFailed(DELETION)
        withTimeout(5_000) { while (!server.messages.containsKey(elsewhere)) delay(5) }

        server.before = {}
        sendsAgain(DELETION)
        awaitSent()
        awaitList { it.row(chat)?.conversationState == ConversationState.Deleted }
        assertEquals(ArchivalStatus.Removed, server.status[chat])
        assertEquals(setOf(elsewhere), server.messages.keys.toSet())
    }

    @Test
    fun whatIsWrittenAfterClearingStays() = withTheChat {
        goesOnline()
        writes("mine")
        awaitSent()
        fixture.outboxSync.setOnline(false)
        service.clearConversation(chat)
        val new = arrayOf(writes("one"), writes("two"))
        goesOnline()
        awaitSent()
        assertHasOnly(*new, lastText = "two")
    }

    @Test
    fun clearedAndDeletedTwiceItsMessagesAreDeletedOnce() = withTheChat {
        has("old")
        service.clearConversation(chat)
        service.deleteConversation(chat)
        service.deleteConversation(chat)
        assertEquals(1, rows(DELETION).size)
        goesOnline()
        awaitSent()
        assertEquals(ArchivalStatus.Removed, server.status[chat])
        assertTrue(server.messages.isEmpty())
    }

    /** Our server has no file of it, so that starting it again makes one. */
    @Test
    fun oneOnlyThisDeviceHadKeepsWhatIsWrittenThen() = withTheChat(isOnlyHere = true) {
        has("old")
        server.before = failing(DELETION)
        val new = deletesStartsAgainAndWritesTwo()
        goesOnline()
        awaitFailed(DELETION)
        server.before = {}
        sendsAgain(DELETION)
        awaitSent()
        assertHasOnly(*new, lastText = "two")
    }

    /** Deleted a second time while the file here still has the first deletion, and then the other person writes. */
    @Test
    fun broughtBackBeforeTheDeletionIsSentItKeepsWhatIsWrittenThen() = withTheChat {
        arrives(fileWith(chat, ArchivalStatus.Removed))
        server.before = failing(DELETION)
        service.deleteConversation(chat)
        service.bringBackConversation(chat, alice, fixture.getConversationFile(chat)!!.awaySince())
        val new = writes("new")
        goesOnline()
        awaitFailed(DELETION)
        server.before = {}
        sendsAgain(DELETION)
        awaitSent()
        assertHasOnly(new, lastText = "new")
    }


    private companion object {
        const val DELETION = DriveOutboxUploader.DeleteFilesByGroupId
        const val CHAT_FILE = DriveOutboxUploader.UpdateFile
    }
}

private fun Outbox.deletedGroups(): List<Uuid> = OutboxSerializer.decode<DeleteFilesByGroupIdOutboxRequest>(this).groupIds
