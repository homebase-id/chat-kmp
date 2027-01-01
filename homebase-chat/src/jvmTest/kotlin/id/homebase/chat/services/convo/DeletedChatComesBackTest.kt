package id.homebase.chat.services.convo

import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.files.DriveOutboxUploader
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.client.drives.files.LocalAppMetadata
import id.homebase.api.client.drives.files.ReactionEntry
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.LastMessageKind
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.XorIdUtil
import id.homebase.core.avatars.ConversationAvatarModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** A deleted one-to-one chat is back, as a normal one, once the other person has written after the deletion. */
class DeletedChatComesBackTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")
    private val chat = XorIdUtil.getNewXorId(me.domainName, alice.domainName)
    private val deletion = System.currentTimeMillis() + 60_000

    private fun withTheChat(localTags: List<Uuid> = emptyList(), test: suspend ConversationListHarness.() -> Unit) = conversationList(me) {
        stream.onBringBackConversation = service::bringBackConversation
        fixture.seedOneOnOne(other = alice.domainName, conversationId = chat, localTags = localTags)
        stream.loadConversation(chat)
        test()
    }

    private val ConversationListHarness.row get() = stream.getConversationById(chat)
    private suspend fun ConversationListHarness.file() = fixture.getConversationFile(chat)!!
    private suspend fun ConversationListHarness.saved() = file().conversationLocalAppData()

    private suspend fun ConversationListHarness.awaitSaved(settled: (ConversationLocalAppDataJson?) -> Boolean) =
        withTimeout(5_000) { while (!settled(saved())) delay(5) }

    /** Our server took the deletion at [at], and this app heard of it. */
    private suspend fun ConversationListHarness.isDeleted(at: Long = deletion) {
        service.deleteConversation(chat)
        arrives(fileWith(chat, ArchivalStatus.Removed, at))
        awaitList { it.row(chat)?.conversationState == ConversationState.Deleted }
    }

    /** What a sync does once it has stopped, here until it is done. */
    private suspend fun ConversationListHarness.loads(vararg files: HomebaseFile, atStart: Boolean = false) {
        files.forEach { fixture.insertHomebaseFile(it) }
        if (atStart) stream.reset()
        stream.runInitialLoad(atStart)
        takesInWhatCame()
    }

    private suspend fun ConversationListHarness.restarts(vararg files: HomebaseFile) = loads(*files, atStart = true)

    private suspend fun ConversationListHarness.assertBack(text: String, unread: Int = 1) {
        awaitList { data -> data.row(chat).let { it?.conversationState == ConversationState.Active && it.unreadCount == unread } }
        stream.enrichAllConversationsWithUnreadCounts("test")
        val row = assertNotNull(row)
        assertEquals(alice.domainName, row.name)
        assertEquals(setOf(me, alice), row.participants.toSet())
        assertEquals(ConversationAvatarModel.Type.Connection to alice, row.avatarModel.type to row.avatarModel.odinId)
        assertEquals(text, row.lastMessage?.text)
        assertEquals(unread, row.unreadCount)
        assertTrue(!file().isSoftDeleted())
    }

    private fun ConversationListHarness.assertAway() = assertEquals(ConversationState.Deleted, row?.conversationState)

    private suspend fun ConversationListHarness.staysAwayAfter(vararg files: HomebaseFile) {
        files.forEach { arrives(it) }
        takesInWhatCame()
        assertAway()
        loads()
        assertAway()
        restarts()
        assertAway()
        assertTrue(file().isSoftDeleted())
    }

    @Test
    fun aMessageHeardLiveBringsItBackForGood() = withTheChat {
        isDeleted()
        arrives(textMessage(chat, "are you there", deletion + 1_000, alice))
        assertBack("are you there")

        loads()
        assertBack("are you there")
        restarts()
        assertBack("are you there")
    }

    @Test
    fun aMessageOfASyncBringsItBackForGood() = withTheChat {
        isDeleted()
        fixture.insertHomebaseFile(textMessage(chat, "are you there", deletion + 1_000, alice))
        stopped(BackendEvent.DriveResult.Completed, files = 1)
        assertBack("are you there")
        restarts()
        assertBack("are you there")
    }

    @Test
    fun messagesThatCameWhileTheAppWasClosedBringItBackAtTheStart() = withTheChat {
        isDeleted()
        restarts(textMessage(chat, "one", deletion + 1_000, alice), textMessage(chat, "two", deletion + 2_000, alice))
        assertBack("two", unread = 2)
    }

    @Test
    fun theNextMessagesCountOnTop() = withTheChat {
        isDeleted()
        for (i in 1..5) arrives(textMessage(chat, "message $i", deletion + i, alice))
        assertBack("message 5", unread = 5)
    }

    @Test
    fun itsRowIsNeverShownWithoutItsPerson() = withTheChat {
        isDeleted()
        val shown = ConcurrentLinkedQueue<ConversationUiModel>()
        val watching = scope.launch { stream.conversations.collect { data -> data.row(chat)?.takeIf { it.conversationState != ConversationState.Deleted }?.let(shown::add) } }
        arrives(textMessage(chat, "are you there", deletion + 1_000, alice))
        awaitList { it.row(chat)?.participants?.isNotEmpty() == true }
        watching.cancel()
        assertEquals(emptyList(), shown.filter { it.name != alice.domainName || it.lastMessage?.text != "are you there" })
    }

    private fun HomebaseFile.deletedToo() =
        copy(fileState = FileState.Deleted, fileMetadata = fileMetadata.copy(updated = fileMetadata.updated.addMilliseconds(10)))

    /** Messages from before it, whose own deletion this device has not heard of. */
    @Test
    fun whatWasDeletedLeavesItAwayAndDoesNotCount() = withTheChat {
        val old = List(3) { textMessage(chat, "old $it", deletion - 1_000 + it, alice) }
        old.forEach { arrives(it) }
        awaitList { it.row(chat)?.unreadCount == 3 }
        // As another device deletes it: here the row stays until the file says so.
        arrives(fileWith(chat, ArchivalStatus.Removed, deletion))
        staysAwayAfter(*old.toTypedArray())

        old.forEach { arrives(it.deletedToo()) }
        arrives(textMessage(chat, "new", deletion + 1_000, alice))
        assertBack("new")
        restarts()
        assertBack("new")
    }

    /** Another device deletes it while the app is open here: the row was there before. */
    @Test
    fun onlyTheNewMessageShowsAndCounts() = withTheChat {
        stream.enrichAllConversationsWithUnreadCounts("test")
        val old = List(3) { textMessage(chat, "old $it", deletion - 1_000 + it, alice) }
        old.forEach { arrives(it) }
        awaitList { it.row(chat)?.unreadCount == 3 }
        old.forEach { fixture.insertHomebaseFile(it.deletedToo()) }
        arrives(fileWith(chat, ArchivalStatus.Removed, deletion))
        awaitList { it.row(chat)?.conversationState == ConversationState.Deleted }
        arrives(textMessage(chat, "new", deletion + 1_000, alice))
        awaitList { it.row(chat)?.conversationState == ConversationState.Active }
        assertEquals("new", row?.lastMessage?.text)
        // Nobody else asks for a count.
        awaitList { it.row(chat)?.unreadCount == 1 }
        assertBack("new")
    }

    /** The app is open, another device deletes the chat, and the message that comes after was written before the last one. */
    @Test
    fun noTextOfADeletedMessageShowsWhenItIsBack() = withTheChat {
        val old = textMessage(chat, "deleted text", deletion - 1_000, alice)
        arrives(old)
        awaitList { it.row(chat)?.lastMessage?.text == "deleted text" }
        arrives(fileWith(chat, ArchivalStatus.Removed, deletion))
        arrives(old.deletedToo())
        arrives(writtenBeforeTheDeletion())
        awaitList { it.row(chat)?.fileUpdated?.toEpochMilliseconds() == deletion + 1 }
        assertEquals(ConversationState.Active, row?.conversationState)
        assertEquals(LastMessageKind.Deleted, row?.lastMessage?.knownKind)
        assertNull(row?.lastMessage?.text)
    }

    /** Here the row is a new one once the file says deleted, and only then the deletions of its messages arrive. */
    @Test
    fun theDeletionsOfItsMessagesDoNotCount() = withTheChat {
        val old = List(3) { textMessage(chat, "old $it", deletion - 1_000 + it, alice) }
        old.forEach { arrives(it) }
        isDeleted()
        old.forEach { arrives(it.deletedToo()) }
        arrives(textMessage(chat, "new", deletion + 1_000, alice))
        awaitList { it.row(chat)?.conversationState == ConversationState.Active }
        assertEquals(1, row?.unreadCount)
    }

    @Test
    fun aMessageThatArrivedBeforeTheDeletionLeavesItAwayHoweverLateThisDeviceGetsIt() = withTheChat {
        isDeleted()
        staysAwayAfter(textMessage(chat, "late", deletion - 1, alice))
    }

    private fun writtenBeforeTheDeletion() = file(
        Uuid.random(), ChatProtocol.MessageFileType, """{"message":"from the train"}""", sender = alice,
        updated = deletion + 1_000, groupId = chat, userDate = deletion - 5_000,
    )

    @Test
    fun aMessageWrittenBeforeTheDeletionThatArrivesAfterItBringsItBack() {
        for (live in listOf(true, false)) withTheChat {
            arrives(textMessage(chat, "", deletion - 1_000, alice).copy(fileState = FileState.Deleted))
            isDeleted()
            if (live) arrives(writtenBeforeTheDeletion()) else restarts(writtenBeforeTheDeletion())
            awaitList { it.row(chat)?.conversationState == ConversationState.Active }
            restarts()
            assertEquals(ConversationState.Active, row?.conversationState)
        }
    }

    @Test
    fun whatIsNoMessageOfTheOtherPersonLeavesItAway() = withTheChat {
        isDeleted()
        val at = deletion + 1_000
        staysAwayAfter(
            textMessage(chat, "mine", at, me),
            message(renamed("a name"), alice, at, conversationId = chat),
            textMessage(chat, "a moment", at, alice).ofType(ChatProtocol.ChatMomentMessageDataType),
            textMessage(chat, "a card's reply", at, alice).ofType(ChatProtocol.ChatAgentUiActionMessageDataType),
            textMessage(chat, "", at, alice).copy(fileState = FileState.Deleted),
        )
    }

    private fun HomebaseFile.ofType(dataType: Int) =
        copy(fileMetadata = fileMetadata.copy(appData = fileMetadata.appData.copy(dataType = dataType)))

    @Test
    fun oneOfSeveralBringsItBackAlsoWhenTheNewestIsDeletedAgain() = withTheChat {
        isDeleted()
        restarts(
            textMessage(chat, "still there", deletion + 1_000, alice),
            textMessage(chat, "", deletion + 2_000, alice).copy(fileState = FileState.Deleted),
        )
        awaitList { it.row(chat)?.conversationState == ConversationState.Active && it.row(chat)?.unreadCount == 1 }
    }

    @Test
    fun aGroupStaysAway() = withTheChat {
        val group = Uuid.random()
        fixture.seedGroup(group, others = listOf(alice.domainName, "bob.test"), archivalStatus = ArchivalStatus.Removed.value)
        stream.loadConversation(group)
        arrives(textMessage(group, "still here", deletion, alice))
        takesInWhatCame()
        assertEquals(ConversationState.Deleted, stream.getConversationById(group)?.conversationState)
        restarts()
        assertEquals(ConversationState.Deleted, stream.getConversationById(group)?.conversationState)
    }

    @Test
    fun whatIsInADeletedGroupIsNotInTheAppsNumber() = withTheChat {
        val group = Uuid.random()
        fixture.seedGroup(group, others = listOf(alice.domainName, "bob.test"), archivalStatus = ArchivalStatus.Removed.value)
        fixture.insertHomebaseFile(textMessage(group, "still here", deletion, alice))
        stream.runInitialLoad(atStart = true)
        assertEquals(1, stream.getConversationById(group)?.unreadCount)
        assertEquals(0, stream.currentUnreadTotal())
    }

    /** Runs [act], and waits until the chat it brings back is written. */
    private suspend fun ConversationListHarness.bringingBack(act: suspend () -> Unit) {
        val done = CompletableDeferred<Unit>()
        stream.onBringBackConversation = { conversationId, from, awaySince ->
            service.bringBackConversation(conversationId, from, awaySince)
            done.complete(Unit)
        }
        act()
        withTimeout(5_000) { done.await() }
    }

    /** Archived here, and [changed] on another device: the message was looked at by what the row still said. */
    private fun aChangeTheListHasNotHeardOfStays(changed: suspend ConversationListHarness.(Uuid) -> HomebaseFile, state: ConversationState) {
        val group = Uuid.random()
        for (id in listOf(group, chat)) withTheChat {
            fixture.seedGroup(group, others = listOf(alice.domainName, "bob.test"))
            service.archiveConversation(id)
            awaitList { it.row(id)?.awaySince != null }
            val file = changed(id)
            fixture.insertHomebaseFile(file)
            bringingBack { arrives(textMessage(id, "before it", deletion - 1, alice)) }
            assertEquals(file, fixture.getConversationFile(id))

            loads()
            assertEquals(state, stream.getConversationById(id)?.conversationState)
        }
    }

    @Test
    fun aDeletionTheListHasNotHeardOfStays() =
        aChangeTheListHasNotHeardOfStays({ fileWith(it, ArchivalStatus.Removed, deletion) }, ConversationState.Deleted)

    @Test
    fun aLaterArchivingTheListHasNotHeardOfStays() = aChangeTheListHasNotHeardOfStays({ id ->
        val content = OdinSystemSerializer.serialize(ConversationLocalAppDataJson(archivedAt = UnixTimeUtc(deletion)))
        fileWith(id, ArchivalStatus.None, deletion).let {
            it.copy(fileMetadata = it.fileMetadata.copy(localAppData = it.fileMetadata.localAppData?.copy(content = content)))
        }
    }, ConversationState.Archived)

    @Test
    fun aFailedWriteIsTriedAgainWithTheNextMessage() = withTheChat {
        isDeleted()
        val asked = AtomicInteger()
        stream.onBringBackConversation = { conversationId, from, awaySince ->
            if (asked.incrementAndGet() == 1) error("forced")
            service.bringBackConversation(conversationId, from, awaySince)
        }
        arrives(textMessage(chat, "one", deletion + 1, alice))
        withTimeout(5_000) { while (asked.get() == 0) delay(5) }
        assertAway()
        arrives(textMessage(chat, "two", deletion + 2, alice))
        assertBack("two", unread = 2)
    }

    @Test
    fun aMessageThatCannotBeReadInADeletedChatLeavesTheOthersTheirs() = withTheChat {
        isDeleted()
        fixture.insertHomebaseFile(textMessage(chat, "unreadable", deletion + 1_000, alice))
        fixture.corruptMessages()
        // The chat's newest, which is read with the chat itself.
        fixture.insertHomebaseFile(textMessage(chat, "", deletion + 2_000, alice).copy(fileState = FileState.Deleted))
        val other = Uuid.random()
        fixture.insertHomebaseFile(conversationFile(other, deletion))
        fixture.insertHomebaseFile(text(other, alice, deletion))
        stream.runInitialLoad(atStart = true)
        assertEquals("hello", stream.getConversationById(other)?.lastMessage?.text)
        assertAway()
    }

    /** Clearing its texts is a write to its file, which our server takes long after the deletion. */
    @Test
    fun aMessageFromBeforeItsTextsWereClearedBringsItBack() = withTheChat {
        service.updateLocalDraft(chat, "a draft")
        isDeleted()
        awaitSaved { it?.draft == null }
        assertEquals(deletion, saved()?.deletedAt?.milliseconds)
        arrives(fileWith(chat, ArchivalStatus.Removed, deletion + 60_000))

        restarts(textMessage(chat, "are you there", deletion + 1_000, alice))
        assertBack("are you there")
    }

    /** The clearing that follows a deletion may not have run: nobody told the list of this one. */
    @Test
    fun itsOldDraftAndPreviewDoNotComeBackWithIt() = withTheChat {
        val old = textMessage(chat, "deleted text", deletion - 1_000, alice)
        arrives(old)
        awaitList { it.row(chat)?.unreadCount == 1 }
        reads(old)
        service.updateLocalDraft(chat, "a draft")
        assertEquals("a draft" to "deleted text", saved()?.draft to saved()?.lastMessagePreview?.text)
        fixture.insertHomebaseFile(fileWith(chat, ArchivalStatus.Removed, deletion))

        service.bringBackConversation(chat, alice, file().awaySince())
        assertTrue(!file().isSoftDeleted())
        assertEquals(null to null, saved()?.draft to saved()?.lastMessagePreview)
    }

    @Test
    fun everyLaterWriteToItsFileKeepsTheTimeOfTheDeletion() = withTheChat {
        isDeleted()
        fixture.optimisticWriter.stampConversationDraft(fixture.chatDriveId, chat, "typed while closing", UnixTimeUtc(deletion))
        // The app clears it again.
        awaitSaved { it != null && it.draft == null }
        assertEquals(deletion, saved()?.deletedAt?.milliseconds)
        arrives(fileWith(chat, ArchivalStatus.Removed, deletion + 60_000))
        fixture.optimisticWriter.stampConversationMomentsSeenUpTo(fixture.chatDriveId, chat, UnixTimeUtc(deletion))
        assertEquals(deletion, saved()?.deletedAt?.milliseconds)
    }

    private suspend fun ConversationListHarness.reads(message: HomebaseFile) {
        service.updateLocalLastReadTime(chat, UnixTimeUtc(message.sqlUserDateMs()))
        service.flushLastReadNow()
    }

    @Test
    fun deletedAgainUnreadItStaysAwayUntilTheNextMessage() = withTheChat {
        service.updateLocalDraft(chat, "a draft")
        isDeleted()
        awaitSaved { it?.draft == null }
        val first = textMessage(chat, "are you there", deletion + 1_000, alice)
        arrives(first)
        awaitList { it.row(chat)?.conversationState == ConversationState.Active }
        takesInWhatCame()

        arrives(first.deletedToo())
        isDeleted(at = deletion + 5_000)
        takesInWhatCame()
        assertAway()
        loads()
        assertAway()

        arrives(textMessage(chat, "and now", deletion + 6_000, alice))
        assertBack("and now")
    }

    @Test
    fun deletedAgainItStaysAway() = withTheChat {
        service.updateLocalDraft(chat, "a draft")
        isDeleted()
        awaitSaved { it?.draft == null }
        val first = textMessage(chat, "are you there", deletion + 1_000, alice)
        arrives(first)
        awaitList { it.row(chat)?.conversationState == ConversationState.Active }
        reads(first)
        assertNull(saved()?.deletedAt)
        takesInWhatCame()

        isDeleted(at = deletion + 5_000)
        staysAwayAfter(first)
        arrives(first.deletedToo())

        restarts(textMessage(chat, "and now", deletion + 6_000, alice))
        assertBack("and now")
    }

    @Test
    fun startedAgainByHandItForgetsTheDeletion() = withTheChat {
        service.updateLocalDraft(chat, "a draft")
        isDeleted()
        awaitSaved { it?.deletedAt != null }
        service.oneOnOneConversationId(alice)
        // Typed before our server has it: here the file still says deleted.
        service.updateLocalDraft(chat, "hi")
        arrives(fileWith(chat, ArchivalStatus.None))
        service.updateLocalDraft(chat, "hi there")
        assertNull(saved()?.deletedAt)
    }

    /** The row follows the file, as a deleted one's does. */
    @Test
    fun anArchivedOneComesBackTheSameWay() {
        for (live in listOf(true, false)) withTheChat {
            service.archiveConversation(chat)
            awaitList { it.row(chat)?.awaySince != null }
            val message = textMessage(chat, "are you there", deletion, alice)
            if (live) arrives(message) else restarts(message)
            assertBack("are you there")
            awaitSaved { it?.archivedAt == null }
            restarts()
            assertBack("are you there")
        }
    }

    /** Runs [act] in the chat, archived with two of Alice's messages from before it unread, and then she writes again. */
    private fun staysArchivedUntilSheWrites(act: suspend ConversationListHarness.(HomebaseFile) -> Unit) {
        for (live in listOf(true, false)) withTheChat {
            val before = System.currentTimeMillis() - 1_000
            val old = List(2) { textMessage(chat, "old $it", before + it, alice) }
            old.forEach { fixture.insertHomebaseFile(it) }
            loads()
            stream.enrichAllConversationsWithUnreadCounts("test")
            assertEquals(2, row?.unreadCount)
            service.archiveConversation(chat)
            awaitList { it.row(chat)?.awaySince != null }

            act(old.last())
            takesInWhatCame()
            assertEquals(ConversationState.Archived, row?.conversationState)
            restarts()
            assertEquals(ConversationState.Archived, row?.conversationState)
            assertTrue(ChatProtocol.ConversationArchivedTag in file().fileMetadata.localAppData?.tags.orEmpty())

            val new = textMessage(chat, "new", deletion, alice)
            if (live) arrives(new) else restarts(new)
            awaitList { it.row(chat)?.conversationState == ConversationState.Active }
        }
    }

    private fun HomebaseFile.changed(change: FileMetadata.() -> FileMetadata) =
        copy(fileMetadata = fileMetadata.change().copy(updated = UnixTimeUtc(deletion)))

    private val heart = """{"emoji":"❤️"}"""

    @Test
    fun ourReactionLeavesItArchivedAndSoDoesTakingItBack() = staysArchivedUntilSheWrites { message ->
        repeat(2) {
            fixture.optimisticWriter.toggleReaction(fixture.chatDriveId, message.fileMetadata.appData.uniqueId!!, heart) { emptyList() }
            takesInWhatCame()
            assertEquals(ConversationState.Archived, row?.conversationState)
        }
    }

    @Test
    fun theirReactionLeavesItArchived() = staysArchivedUntilSheWrites { message ->
        arrives(message.changed { copy(reactionPreview = ReactionSummary(reactions = mapOf(heart to ReactionEntry(heart, 1, heart)))) })
    }

    @Test
    fun readingItLeavesItArchived() = staysArchivedUntilSheWrites { message ->
        reads(message)
        arrives(message.changed { copy(localAppData = LocalAppMetadata(readTime = UnixTimeUtc(deletion))) })
    }

    @Test
    fun anEditOrADeletionLeavesItArchived() {
        staysArchivedUntilSheWrites { message ->
            arrives(message.changed { copy(appData = appData.copy(content = """{"message":"other words","isEdited":true}""")) })
        }
        staysArchivedUntilSheWrites { arrives(it.deletedToo()) }
    }

    @Test
    fun anArchivedOneIsBackAlsoWhenTheNewestOfSeveralIsDeletedAgain() {
        for (live in listOf(true, false)) withTheChat {
            service.archiveConversation(chat)
            awaitList { it.row(chat)?.awaySince != null }
            val messages = arrayOf(
                textMessage(chat, "still there", deletion, alice),
                textMessage(chat, "", deletion + 1_000, alice).copy(fileState = FileState.Deleted),
            )
            if (live) messages.forEach { arrives(it) } else restarts(*messages)
            awaitList { it.row(chat)?.conversationState == ConversationState.Active }
        }
    }

    @Test
    fun archivedBeforeTheDeletionItComesBackAsANormalChat() = withTheChat(localTags = listOf(ChatProtocol.ConversationArchivedTag)) {
        isDeleted()
        writesOfItsFile()
        bringingBack { restarts(textMessage(chat, "are you there", deletion + 1_000, alice)) }
        assertBack("are you there")
        restarts()
        assertBack("are you there")
        // Our server must have it active before it answers the tag write.
        assertEquals(chat, fixture.drainOutboxInDependencyOrder().single { it.uploadType == DriveOutboxUploader.UpdateLocalMetadataTags }.dependencyUniqueId)
    }

    private suspend fun ConversationListHarness.writesOfItsFile() =
        fixture.drainOutboxInDependencyOrder().mapNotNull { it.asUpdateFileRequestOrNull() }

    @Test
    fun onlyOurOwnServerIsTold() = withTheChat {
        isDeleted()
        writesOfItsFile()
        restarts(textMessage(chat, "are you there", deletion + 1_000, alice))
        withTimeout(5_000) { while (fixture.outboxRowCount() == 0L) delay(5) }
        val write = writesOfItsFile().single()
        assertEquals(ArchivalStatus.None, write.metadata.appData.archivalStatus)
        assertEquals(emptyList(), write.instructions.recipients)
    }

    /** Another device was first. */
    @Test
    fun aChatThatIsBackAlreadyIsNotWritten() = withTheChat {
        val rows = fixture.outboxRowCount()
        service.bringBackConversation(chat, alice, awaySince = null)
        assertEquals(rows, fixture.outboxRowCount())
    }

    /** Each message asks, and the file is written for one of them. Archived before apps kept the time, so that none is refused for it. */
    @Test
    fun severalMessagesAtOnceWriteItsFileOnce() {
        for (isArchived in listOf(true, false)) withTheChat(localTags = listOfNotNull(ChatProtocol.ConversationArchivedTag.takeIf { isArchived })) {
            if (!isArchived) isDeleted()
            val before = file().fileMetadata.updated.milliseconds
            val done = AtomicInteger()
            stream.onBringBackConversation = { conversationId, from, awaySince ->
                List(5) { scope.async { service.bringBackConversation(conversationId, from, awaySince) } }.awaitAll()
                done.incrementAndGet()
            }
            arrives(textMessage(chat, "are you there", deletion + 1_000, alice))
            withTimeout(5_000) { while (done.get() == 0) delay(5) }
            // Of an archived one its tag and its time.
            assertEquals(before + if (isArchived) 2 else 1, file().fileMetadata.updated.milliseconds)
            loads()
            assertBack("are you there")
            assertEquals(1, done.get())
        }
    }
}
