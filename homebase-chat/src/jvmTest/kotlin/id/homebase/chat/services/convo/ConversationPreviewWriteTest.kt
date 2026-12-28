package id.homebase.chat.services.convo

import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.files.LocalAppMetadata
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import com.mohamedrejeb.richeditor.model.RichTextState
import id.homebase.chat.conversationlist.ConversationLifecycleHandler
import id.homebase.chat.conversationlist.ConversationListUiAction
import id.homebase.chat.conversationlist.ConversationListUiState
import id.homebase.chat.conversationlist.MessageListUiState
import id.homebase.chat.data.ConversationState
import id.homebase.chat.unwired
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.data.LastMessageKind
import id.homebase.chat.data.textPreview
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.mapToMessageData
import id.homebase.chat.services.testContactService
import id.homebase.chat.services.outbox.MAX_LOCAL_APP_DATA_BYTES
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * The conversation file's last-message preview from the event that a message arrived to the write that goes out: the real
 * list, the real service and a real database. [ConversationServiceLastReadDebounceTest] says how writes are counted.
 */
class ConversationPreviewWriteTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")
    private val base = System.currentTimeMillis() + 60_000

    private val others = listOf(alice.domainName, "bob.test")

    private enum class Group { OldStyle, RunByUs, RunByBoth, MadeByAlice }

    private inner class App(
        val fixture: ConversationServiceTestFixture,
        val stream: ConversationStream,
        val service: ConversationService,
        val convoId: Uuid,
    ) : AutoCloseable {
        /** How often the list asked for a write of its own. */
        @Volatile var asked = 0

        val row: ConversationUiModel get() = stream.getConversationById(convoId)!!

        /** The list takes events in on its own; [settled] is what says it has. */
        suspend fun await(settled: (ConversationUiModel) -> Boolean) = withTimeout(5_000) {
            stream.conversations.first { data -> data.items.firstOrNull { it.id == convoId }?.let(settled) == true }
        }

        val ConversationUiModel.isMarked get() = dirty || previewDue

        suspend fun write() = service.flushLastReadNow()

        suspend fun fileContent() = fixture.getConversationFile(convoId)!!.fileMetadata.localAppData?.content.orEmpty()

        suspend fun saved() = fileContent().ifEmpty { null }?.let { OdinSystemSerializer.deserialize<ConversationLocalAppDataJson>(it) }

        suspend fun fileUpdated() = fixture.getConversationFile(convoId)!!.fileMetadata.updated.milliseconds

        suspend fun arrives(message: HomebaseFile) {
            fixture.insertHomebaseFile(message)
            fixture.eventBus.emit(BackendEvent.DataEvent.BatchReceived(fixture.chatDriveId, listOf(message)))
        }

        /** By a sync, which says only that it's done. */
        suspend fun synced(vararg messages: HomebaseFile) {
            messages.forEach { fixture.insertHomebaseFile(it) }
            fixture.eventBus.emit(BackendEvent.DriveEvent.Stopped(fixture.chatDriveId, messages.size, BackendEvent.DriveResult.Completed))
        }

        suspend fun comes(message: HomebaseFile, live: Boolean) = if (live) arrives(message) else synced(message)

        fun message(text: String, sentAt: Long, from: OdinId = alice, pending: Boolean = false) = file(
            Uuid.random(), ChatProtocol.MessageFileType, content = """{"message":"$text"}""", sender = from, updated = sentAt,
            groupId = convoId, userDate = sentAt, versionTag = Uuid.random().takeUnless { pending },
            localTags = if (pending) listOf(ChatProtocol.isPendingSendTag) else emptyList(),
        )

        fun HomebaseFile.changedTo(text: String?): HomebaseFile = copy(
            fileState = if (text == null) FileState.Deleted else FileState.Active,
            fileMetadata = fileMetadata.copy(
                updated = fileMetadata.updated.addMilliseconds(10),
                appData = fileMetadata.appData.copy(content = text?.let { """{"message":"$it","isEdited":true}""" } ?: ""),
            ),
        )

        /** The chat's file as our server has it once [archivalStatus] is on it. */
        suspend fun fileWith(archivalStatus: ArchivalStatus): HomebaseFile = fixture.getConversationFile(convoId)!!.let {
            it.copy(fileMetadata = it.fileMetadata.copy(
                updated = it.fileMetadata.updated.addMilliseconds(10),
                appData = it.fileMetadata.appData.copy(archivalStatus = archivalStatus),
            ))
        }

        suspend fun readWithADraft() {
            arrives(message("a secret", base))
            await { it.unreadCount == 1 }
            readUpTo(base)
            write()
            await { !it.isMarked }
            service.updateLocalDraft(convoId, "a secret draft")
        }

        suspend fun loadsTheList() = fixture.eventBus.emit(BackendEvent.DriveEvent.Stopped(fixture.chatDriveId, 1, BackendEvent.DriveResult.Completed))

        suspend fun appStartsAgain() {
            stream.reset()
            loadsTheList()
        }

        suspend fun awaitCleared() = withTimeout(5_000) { while ("secret" in fileContent()) delay(10) }

        suspend fun assertNoTexts() {
            assertNull(saved()?.draft)
            assertNull(saved()?.lastMessagePreview)
            assertEquals(base, saved()?.lastReadTime?.milliseconds, "the read time stays")
            delay(300)
            assertTrue(stream.getConversationById(convoId)?.conversationState in listOf(null, ConversationState.Deleted))
        }

        suspend fun readUpTo(ms: Long) = service.updateLocalLastReadTime(convoId, UnixTimeUtc(ms))

        /** As the list has it now, and after a sync loads it anew; what the chat itself shows is the same. */
        suspend fun shows(text: String, unread: Int) {
            await { it.lastMessage?.text == text && it.unreadCount == unread }
            chatAgrees(text, unread)
            stream.removeConversation(convoId)
            fixture.eventBus.emit(BackendEvent.DriveEvent.Stopped(fixture.chatDriveId, 1, BackendEvent.DriveResult.Completed))
            await { it.lastMessage?.text == text && it.unreadCount == unread }
            chatAgrees(text, unread)
        }

        private suspend fun chatAgrees(text: String, unread: Int) {
            val inChat = fixture.dbm.driveMainIndex
                .selectHomebaseFilesByFileTypes(fixture.testIdentityId, fixture.chatDriveId, listOf(ChatProtocol.MessageFileType))
                .mapNotNull { mapToMessageData(it, fixture.credentialsManager) }
                .filter { !it.isStatusMessage && !it.isHiddenByExit(row.exitedAt) }
            assertEquals(text, inChat.maxBy { it.userDate }.content)
            assertEquals(unread, inChat.count { it.userDate > row.lastRead })
        }

        suspend fun awaitLeft(): Long {
            await { it.conversationState == ConversationState.Left && it.exitedAt != null }
            return assertNotNull(row.exitedAt).toEpochMilliseconds()
        }

        fun addedAgain(at: Long) =
            message(added(me, info("Hikers", listOf(me, alice), listOf(alice), of = convoId, creator = alice)), alice, at, convoId)

        suspend fun removedByAlice(at: Long, live: Boolean) {
            val removal = message(removed(me), alice, at, convoId)
            comes(removal, live)
            await { it.conversationState == ConversationState.Removed && it.exitedAt?.toEpochMilliseconds() == at }
        }

        override fun close() = fixture.close()
    }

    private suspend fun start(debounceMs: Long, previewDebounceMs: Long, convoId: Uuid, group: Group?, scope: CoroutineScope): App {
        val fixture = ConversationServiceTestFixture(me.domainName)
        lateinit var stream: ConversationStream
        val service = fixture.build(scope = scope, lastReadDebounceMs = debounceMs, previewDebounceMs = previewDebounceMs, participantLookup = {
            stream = ConversationStream(
                credentialsManager = fixture.credentialsManager,
                contactService = testContactService(fixture.dbm, fixture.credentialsManager, fixture.eventBus, scope),
                ownerSessionRepository = signedOutOwner(),
                dbm = fixture.dbm,
                eventBus = fixture.eventBus,
                scope = scope,
                shareCacheWriter = unwired(),
                imageLoader = unwired(),
                cacheStorage = unwired(),
                optimisticWriter = fixture.optimisticWriter,
                optionalDriveActivation = unwired(),
                groupChanges = fixture.groupChanges,
            )
            stream
        })
        val other = if (convoId == ChatProtocol.ConversationWithYourselfId) me else alice
        when (group) {
            null -> fixture.seedOneOnOne(other = other.domainName, conversationId = convoId)
            Group.OldStyle -> fixture.seedLegacyGroup(others, convoId)
            Group.RunByUs -> fixture.seedGroup(convoId, others, adminDomains = listOf(me.domainName))
            Group.RunByBoth -> fixture.seedGroup(convoId, others, adminDomains = listOf(me.domainName, alice.domainName))
            Group.MadeByAlice -> fixture.seedGroup(convoId, others, adminDomains = listOf(alice.domainName), author = alice.domainName)
        }
        stream.loadConversation(convoId)
        return App(fixture, stream, service, convoId).also { app ->
            stream.onPreviewDue = {
                app.asked++
                service.writePreviewsSoon()
            }
        }
    }

    private fun app(
        debounceMs: Long = Long.MAX_VALUE / 2,
        previewDebounceMs: Long = debounceMs,
        conversationId: Uuid = Uuid.random(),
        group: Group? = null,
        test: suspend App.() -> Unit,
    ) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            start(debounceMs, previewDebounceMs, conversationId, group, scope).use {
                try {
                    it.test()
                } finally {
                    // Before the database closes under what still runs: that would fail whichever test comes next.
                    scope.coroutineContext.job.cancelAndJoin()
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun receivingAnUnreadMessageWritesNothing() = app {
        val before = fileUpdated()
        arrives(message("unread", base))
        await { it.unreadCount == 1 && it.lastMessage?.text == "unread" }
        assertEquals(0, asked)
        write()
        assertEquals(before, fileUpdated())
        assertEquals(0, fixture.outboxRowCount())
    }

    @Test
    fun readingWritesOnceTheReadTimeAndThePreviewTogether() = app {
        val before = fileUpdated()
        arrives(message("**hello** there", base))
        await { it.unreadCount == 1 }
        readUpTo(base)
        write()
        assertEquals(before + 1, fileUpdated(), "one write")
        assertEquals(1, fixture.outboxRowCount())
        assertEquals(base, saved()?.lastReadTime?.milliseconds)
        assertEquals(base, saved()?.latestMessageTimestamp?.milliseconds)
        val preview = assertNotNull(saved()?.lastMessagePreview)
        assertEquals("hello there", preview.text)
        assertEquals(alice, preview.from)
        assertEquals(base, preview.at.milliseconds)

        await { it.storedPreview != null && !it.isMarked }
        write()
        assertEquals(before + 1, fileUpdated(), "and nothing more")
    }

    @Test
    fun theListShowsWhileItsFirstSyncStillAsksForTheMessages() = app {
        arrives(message("hello there", base))
        await { it.unreadCount == 1 }
        readUpTo(base)
        write()
        stream.reset()

        fixture.eventBus.emit(BackendEvent.DriveEvent.Progress(fixture.chatDriveId, 1))

        // Not just the row: the write's own event can bring that by itself.
        withTimeout(5_000) { stream.conversations.first { it.dataReady } }
        assertEquals("hello there", row.lastMessage?.text)
        assertFalse(stream.conversations.value.enrichment.hasLastMessages)
        assertEquals(base, row.latestMessageTimestamp.toEpochMilliseconds())
    }

    @Test
    fun markedAsReadFromANotificationTheFileGetsThePreviewToo() = app {
        fixture.insertHomebaseFile(message("while the app was closed", base))
        stream.removeConversation(convoId)
        stream.loadConversation(convoId)
        readUpTo(base)
        write()
        assertEquals("while the app was closed", saved()?.lastMessagePreview?.text)
    }

    @Test
    fun ourOwnMessageIsWrittenOnceTheServerHasIt() = app {
        val before = fileUpdated()
        val mine = message("mine", base, from = me, pending = true)
        arrives(mine)
        await { it.lastMessageHere?.isPendingSend == true }
        write()
        assertEquals(before, fileUpdated(), "not while it is being sent")

        fixture.optimisticWriter.updateLocalTags(fixture.chatDriveId, mine.fileMetadata.appData.uniqueId!!, emptyList())
        await { it.isMarked }
        write()
        assertEquals(before + 1, fileUpdated())
        assertEquals("mine", saved()?.lastMessagePreview?.text)
        assertEquals(me, saved()?.lastMessagePreview?.from)
    }

    @Test
    fun ourOwnMessageFromAnotherDeviceWritesNothingHere() = app {
        val before = fileUpdated()
        arrives(message("from my phone", base, from = me))
        await { it.lastMessage?.text == "from my phone" }
        write()
        assertEquals(before, fileUpdated())
    }

    @Test
    fun anEditAndADeletionLeaveNoOldTextInTheFile() = app {
        val message = message("first secret", base)
        arrives(message)
        await { it.unreadCount == 1 }
        readUpTo(base)
        write()
        await { it.storedPreview?.text == "first secret" && !it.isMarked }
        val before = fileUpdated()

        val edited = message.changedTo("second secret")
        arrives(edited)
        await { it.isMarked }
        write()
        assertEquals("second secret", saved()?.lastMessagePreview?.text)
        assertFalse("first secret" in fileContent())
        await { it.storedPreview?.text == "second secret" && !it.isMarked }

        arrives(edited.changedTo(null))
        await { it.isMarked }
        write()
        assertEquals(LastMessageKind.Deleted, saved()?.lastMessagePreview?.knownKind)
        assertFalse("secret" in fileContent())
        assertEquals(before + 2, fileUpdated(), "one write each")
        assertEquals(base, saved()?.lastReadTime?.milliseconds, "the read time stays")
    }

    @Test
    fun anEditAfterTheWriteAsksAgain() = app {
        val message = message("one", base)
        arrives(message)
        await { it.unreadCount == 1 }
        readUpTo(base)
        write()
        await { it.storedPreview?.text == "one" && !it.isMarked }
        assertEquals(0, asked)

        val edited = message.changedTo("two")
        arrives(edited)
        await { it.isMarked }
        write()
        assertEquals("two", saved()?.lastMessagePreview?.text)
        arrives(edited.changedTo("three"))
        await { it.isMarked }
        withTimeout(5_000) { while (asked < 2) delay(10) }
        write()
        assertEquals("three", saved()?.lastMessagePreview?.text)
        await { !it.isMarked }
    }

    @Test
    fun removingTheLastNoteToSelfPutsTheOneBeforeItInTheFileThenNone() = app(conversationId = ChatProtocol.ConversationWithYourselfId) {
        val first = message("first note", base, from = me)
        val second = message("second note", base + 5, from = me)
        arrives(first)
        arrives(second)
        await { it.lastMessage?.text == "second note" }
        readUpTo(base + 5)
        write()
        await { it.storedPreview?.text == "second note" && !it.isMarked }

        arrives(second.changedTo(null))
        await { it.isMarked && it.lastMessage?.text == "first note" }
        write()
        assertEquals("first note", saved()?.lastMessagePreview?.text)
        assertFalse("second note" in fileContent())
        await { it.storedPreview?.text == "first note" && !it.isMarked }

        arrives(first.changedTo(null))
        await { it.isMarked && it.lastMessage == null }
        write()
        assertNull(saved()?.lastMessagePreview)
        assertFalse("note" in fileContent())
    }

    @Test
    fun aMessageRemovedBeforeItWasSentLeavesTheRow() = app {
        arrives(message("before", base))
        await { it.lastMessage?.text == "before" }
        val unsent = message("oops", base + 5, from = me, pending = true)
        arrives(unsent)
        await { it.lastMessage?.text == "oops" }

        assertTrue(fixture.optimisticWriter.removeOptimisticFile(fixture.chatDriveId, unsent.fileMetadata.appData.uniqueId!!))
        await { it.lastMessage?.text == "before" }
        assertEquals(base, row.latestMessageTimestamp.toEpochMilliseconds())
        assertEquals(1, row.unreadCount)
    }

    @Test
    fun theOnlyMessageRemovedBeforeItWasSentLeavesAnEmptyChat() = app {
        val unsent = message("oops", base, from = me, pending = true)
        arrives(unsent)
        await { it.lastMessage?.text == "oops" }
        fixture.optimisticWriter.removeOptimisticFile(fixture.chatDriveId, unsent.fileMetadata.appData.uniqueId!!)
        await { it.isKnownEmpty }
    }

    @Test
    fun anOlderMessageThatShowsAgainCountsAsUnread() = app {
        val unsent = message("oops", base + 5, from = me, pending = true)
        arrives(unsent)
        await { it.lastMessage?.text == "oops" }
        arrives(message("sent before that, arrived after", base))
        fixture.optimisticWriter.removeOptimisticFile(fixture.chatDriveId, unsent.fileMetadata.appData.uniqueId!!)
        await { it.lastMessage?.text == "sent before that, arrived after" && it.unreadCount == 1 }
    }

    @Test
    fun removingAnUnsentMessageLeavesARowThatShowsAnother() = app {
        val unsent = message("oops", base, from = me, pending = true)
        arrives(unsent)
        arrives(message("a reply", base + 5))
        await { it.lastMessage?.text == "a reply" }
        val shown = row
        fixture.optimisticWriter.removeOptimisticFile(fixture.chatDriveId, unsent.fileMetadata.appData.uniqueId!!)
        arrives(message("one more", base + 9))
        await { it.lastMessage?.text == "one more" }
        assertEquals(shown.unreadCount + 1, row.unreadCount)
    }

    @Test
    fun twoNotesRemovedBeforeTheWriteLeaveNeitherInTheFile() = app(conversationId = ChatProtocol.ConversationWithYourselfId) {
        val notes = listOf("first", "second", "third").mapIndexed { i, text -> message("$text note", base + i, from = me) }
        notes.forEach { arrives(it) }
        await { it.lastMessage?.text == "third note" }
        readUpTo(base + 2)
        write()
        await { it.storedPreview?.text == "third note" && !it.isMarked }

        arrives(notes[2].changedTo(null))
        await { it.lastMessage?.text == "second note" }
        arrives(notes[1].changedTo(null))
        await { it.lastMessage?.text == "first note" }
        write()
        assertEquals("first note", saved()?.lastMessagePreview?.text)
    }

    @Test
    fun theFilesNoteRemovedBehindANewerRemovedOneGoesToo() = app(conversationId = ChatProtocol.ConversationWithYourselfId) {
        val notes = listOf("first", "second", "third").mapIndexed { i, text -> message("$text note", base + i, from = me) }
        arrives(notes[0])
        arrives(notes[1])
        await { it.lastMessage?.text == "second note" }
        readUpTo(base + 1)
        write()
        await { it.storedPreview?.text == "second note" && !it.isMarked }

        synced(notes[1].changedTo(null), notes[2].changedTo(null))
        await { it.isMarked && it.lastMessage?.text == "first note" }
        write()
        assertEquals("first note", saved()?.lastMessagePreview?.text)
    }

    @Test
    fun whatAnotherDeviceAlreadyWroteIsNotWrittenAgain() = app {
        val message = message("secret", base)
        arrives(message)
        await { it.unreadCount == 1 }
        readUpTo(base)
        write()
        await { it.storedPreview?.text == "secret" && !it.isMarked }

        arrives(message.changedTo(null))
        await { it.isMarked }
        val deleted = row.lastMessage
        fixture.optimisticWriter.stampConversationLastReadTime(fixture.chatDriveId, convoId, UnixTimeUtc(base)) { deleted }
        val before = fileUpdated()
        write()
        assertEquals(before, fileUpdated())
        await { !it.isMarked }
    }

    @Test
    fun theWriteGoesOutByItselfAfterTheDelay() = app(debounceMs = 50) {
        val mine = message("mine", base, from = me, pending = true)
        arrives(mine)
        await { it.lastMessageHere?.isPendingSend == true }
        fixture.optimisticWriter.updateLocalTags(fixture.chatDriveId, mine.fileMetadata.appData.uniqueId!!, emptyList())
        withTimeout(5_000) { while (saved()?.lastMessagePreview?.text != "mine") delay(20) }
        await { !it.isMarked }
        assertEquals(1, fixture.outboxRowCount())
    }

    @Test
    fun ourOwnMessageInAnOpenChatGoesOutWithTheReadTimeThatFollows() = app(debounceMs = 50, previewDebounceMs = Long.MAX_VALUE / 2) {
        val before = fileUpdated()
        val mine = message("mine", base, from = me, pending = true)
        arrives(mine)
        await { it.lastMessageHere?.isPendingSend == true }
        fixture.optimisticWriter.updateLocalTags(fixture.chatDriveId, mine.fileMetadata.appData.uniqueId!!, emptyList())
        await { it.isMarked }
        readUpTo(base)
        withTimeout(5_000) { while (saved()?.lastReadTime?.milliseconds != base) delay(20) }
        await { !it.isMarked }
        assertEquals("mine", saved()?.lastMessagePreview?.text)
        assertEquals(before + 1, fileUpdated(), "one write")
    }

    @Test
    fun aDeletionFoundTogetherWithANewerMessageLeavesNoOldText() = app {
        val secret = message("secret", base)
        arrives(secret)
        await { it.unreadCount == 1 }
        readUpTo(base)
        write()
        await { it.storedPreview?.text == "secret" && !it.isMarked }

        synced(secret.changedTo(null), message("unread", base + 5))
        await { it.isMarked && it.lastMessage?.text == "unread" }
        write()
        assertEquals(LastMessageKind.Deleted, saved()?.lastMessagePreview?.knownKind)
        assertFalse("secret" in fileContent())
    }

    @Test
    fun aDeletionFoundByReloadingTheChatIsWrittenToo() = app {
        val secret = message("secret", base)
        arrives(secret)
        await { it.unreadCount == 1 }
        readUpTo(base)
        write()
        await { it.storedPreview?.text == "secret" && !it.isMarked }

        fixture.insertHomebaseFile(secret.changedTo(null))
        stream.loadConversation(convoId)
        assertTrue(row.previewDue)
        assertEquals(1, asked)
        write()
        assertFalse("secret" in fileContent())
    }

    @Test
    fun aWriteUnderWayIsFinishedWhenAnotherIsAskedFor() = app(debounceMs = 1) {
        val message = message("read", base)
        arrives(message)
        await { it.unreadCount == 1 }
        readUpTo(base)
        withTimeout(5_000) { while (saved()?.lastReadTime == null) service.writePreviewsSoon() }
        withTimeout(5_000) { while (fixture.outboxRowCount() == 0L) delay(5) }
        await { !it.isMarked }
    }

    @Test
    fun aLongDraftComesBeforeThePreview() = app {
        arrives(message("👨‍👩‍👧‍👦".repeat(40), base))
        await { it.unreadCount == 1 }
        fixture.optimisticWriter.stampConversationDraft(fixture.chatDriveId, convoId, "d".repeat(2_000), UnixTimeUtc(base))
        readUpTo(base)
        write()
        assertTrue(fileContent().encodeToByteArray().size <= MAX_LOCAL_APP_DATA_BYTES)
        assertEquals(base, saved()?.lastReadTime?.milliseconds)
        assertEquals(2_000, saved()?.draft?.length)
        assertNull(saved()?.lastMessagePreview)
        await { !it.isMarked }
    }

    @Test
    fun readingAChatWithoutMessagesDoesNotMakeItOneThatHadThem() = app {
        stream.advancedLastRead(convoId, Instant.fromEpochMilliseconds(base))
        write()
        assertEquals(base, saved()?.lastReadTime?.milliseconds)
        assertNull(saved()?.latestMessageTimestamp)
        assertTrue(stream.getConversationById(convoId)!!.isKnownEmpty)

        val made = fixture.getConversationFile(convoId)!!.fileMetadata.created
        fixture.optimisticWriter.stampConversationLastReadTime(fixture.chatDriveId, convoId, UnixTimeUtc(base), latestMessageTimestamp = made)
        val row = ConversationMapper(fixture.credentialsManager, fixture.dbm).mapToBasic(fixture.getConversationFile(convoId)!!)
        assertTrue(row.isKnownEmpty, "saved by an older version")
    }

    @Test
    fun aWriteForThePreviewAloneNeverPutsTheReadTimeBack() = app {
        fixture.optimisticWriter.stampConversationLastReadTime(fixture.chatDriveId, convoId, UnixTimeUtc(base + 100))
        fixture.optimisticWriter.stampConversationLastReadTime(fixture.chatDriveId, convoId, UnixTimeUtc(base))
        assertEquals(base + 100, saved()?.lastReadTime?.milliseconds)
    }

    @Test
    fun aDeletedChatsTextsGoOnceOurServerTookTheDeletion() = app {
        readWithADraft()
        service.deleteConversation(convoId)
        stream.onConversationDeleted(convoId)
        assertTrue("a secret draft" in fileContent(), "a deletion that fails keeps the draft")

        val deleted = fileWith(ArchivalStatus.Removed)
        arrives(deleted)
        awaitCleared()
        assertNoTexts()
        assertEquals(deleted.fileMetadata.updated.milliseconds + 1, fileUpdated(), "one write")

        loadsTheList()
        delay(300)
        assertNull(stream.getConversationById(convoId))
    }

    @Test
    fun aChatDeletedEarlierLosesItsTextsAtTheNextStart() = app {
        readWithADraft()
        fixture.insertHomebaseFile(fileWith(ArchivalStatus.Removed))
        appStartsAgain()
        awaitCleared()
        assertNoTexts()
    }

    @Test
    fun aChatDeletedInThisSessionIsClearedByALoadToo() = app {
        readWithADraft()
        stream.onConversationDeleted(convoId)
        fixture.insertHomebaseFile(fileWith(ArchivalStatus.Removed))
        loadsTheList()
        awaitCleared()
        assertNoTexts()
    }

    @Test
    fun aDeletedChatWithoutTextsIsNotWritten() = app {
        readUpTo(base)
        write()
        val deleted = fileWith(ArchivalStatus.Removed)
        arrives(deleted)
        await { it.conversationState == ConversationState.Deleted }
        appStartsAgain()
        await { it.conversationState == ConversationState.Deleted }
        delay(300)
        assertEquals(deleted.fileMetadata.updated.milliseconds, fileUpdated())
    }

    @Test
    fun aChatStartedAgainKeepsItsDraft() = app {
        readWithADraft()
        fixture.optimisticWriter.clearDeletedConversationTexts(fixture.chatDriveId, convoId)
        assertEquals("a secret draft", saved()?.draft)
        assertEquals("a secret", saved()?.lastMessagePreview?.text)
    }

    @Test
    fun aChatDeletedASecondTimeIsClearedAgain() = app {
        readWithADraft()
        arrives(fileWith(ArchivalStatus.Removed))
        awaitCleared()
        arrives(fileWith(ArchivalStatus.None))
        service.updateLocalDraft(convoId, "a second secret")
        arrives(fileWith(ArchivalStatus.Removed))
        awaitCleared()
        assertNoTexts()
    }

    @Test
    fun theSameDraftIsSavedAgainInAChatStartedAgain() = app {
        readWithADraft()
        arrives(fileWith(ArchivalStatus.Removed))
        awaitCleared()
        arrives(fileWith(ArchivalStatus.None))
        service.readDraft(convoId) // as opening it does
        service.updateLocalDraft(convoId, "a secret draft")
        assertEquals("a secret draft", saved()?.draft)
    }

    @Test
    fun deletingTheOpenChatEmptiesTheTextFieldBeforeItCloses() = app {
        val field = RichTextState().apply { setText("typed") }
        val atClose = CompletableDeferred<String>()
        ConversationLifecycleHandler(
            scope = CoroutineScope(currentCoroutineContext()),
            uiState = MutableStateFlow(ConversationListUiState(selectedConversationId = convoId)),
            messagesUiState = MutableStateFlow(MessageListUiState()),
            messageInputTextState = field,
            conversationService = service,
            conversationStream = stream,
            credentialsManager = fixture.credentialsManager,
            reportUrlFor = { "" },
            sendEvent = {},
            dispatch = { if (it is ConversationListUiAction.ClearSelection) atClose.complete(field.annotatedString.text) },
        ).handleConfirmDeleteConversation(ConversationListUiAction.ConfirmDeleteConversation(convoId))
        assertEquals("", withTimeout(5_000) { atClose.await() })
    }

    @Test
    fun anotherWriteOfTheFileKeepsThePreview() = app {
        arrives(message("hello", base))
        await { it.unreadCount == 1 }
        readUpTo(base)
        write()
        fixture.optimisticWriter.stampConversationDraft(fixture.chatDriveId, convoId, "a draft", UnixTimeUtc(base))
        assertEquals("hello", saved()?.lastMessagePreview?.text)
        assertEquals("a draft", saved()?.draft)
    }

    @Test
    fun aNewerPreviewFromAnotherDeviceStaysInTheFile() = app {
        arrives(message("older", base))
        await { it.unreadCount == 1 }
        readUpTo(base)
        // Written after this device last looked at the file.
        fixture.optimisticWriter.stampConversationLastReadTime(fixture.chatDriveId, convoId, UnixTimeUtc(base + 9)) {
            textPreview("newer", base + 9, alice)
        }
        await { it.storedPreview?.text == "newer" }
        assertEquals("newer", row.lastMessage?.text)
        write()
        assertEquals("newer", saved()?.lastMessagePreview?.text)
    }

    @Test
    fun aGroupLeftShowsAndCountsNothingSentAfterThatHoweverWeLeave() {
        for (group in Group.entries) app(group = group) {
            val sentBefore = System.currentTimeMillis() - 1_000
            synced(message("before", sentBefore))
            await { it.unreadCount == 1 }

            service.leaveGroup(convoId, forceLocalOnly = group == Group.RunByUs)
            assertTrue(awaitLeft() in sentBefore..<base)
            arrives(message("after", base))
            shows("before", unread = 1)

            readUpTo(sentBefore)
            assertEquals(0, row.unreadCount)
            write()
            assertEquals("before", saved()?.lastMessagePreview?.text)
        }
    }

    @Test
    fun removedARowDropsWhatWasSentAfterThat() = app(group = Group.MadeByAlice) {
        arrives(message("before", base))
        arrives(message("after", base + 1_000))
        await { it.unreadCount == 2 }
        removedByAlice(base + 500, live = true)
        shows("before", unread = 1)
    }

    @Test
    fun anUnsentMessageRemovedAfterWeWereOutLeavesTheRowToTheOneBeforeIt() = app(group = Group.MadeByAlice) {
        arrives(message("before", base))
        val unsent = message("oops", base + 50, from = me, pending = true)
        arrives(unsent)
        await { it.lastMessage?.text == "oops" }
        removedByAlice(base + 100, live = true)
        synced(message("after", base + 200))
        fixture.optimisticWriter.removeOptimisticFile(fixture.chatDriveId, unsent.fileMetadata.appData.uniqueId!!)
        shows("before", unread = 1)
    }

    @Test
    fun removedAndAddedAgainTheRowFollowsTheChat() {
        for (live in listOf(true, false)) app(group = Group.MadeByAlice) {
            arrives(message("before", base))
            await { it.unreadCount == 1 }
            removedByAlice(base + 100, live)
            synced(message("in between", base + 200))
            shows("before", unread = 1)

            val again = addedAgain(base + 300)
            comes(again, live)
            await { it.conversationState == ConversationState.Active }
            shows("in between", unread = 2)
        }
    }

    @Test
    fun leftAndAddedAgainThenDeclinedOrLeftASecondTime() {
        for (live in listOf(true, false)) for (declines in listOf(true, false)) app(group = Group.MadeByAlice) {
            synced(message("before", System.currentTimeMillis() - 1_000))
            await { it.unreadCount == 1 }
            service.leaveGroup(convoId)
            val first = awaitLeft()
            synced(message("in between", first + 100))
            shows("before", unread = 1)

            val again = addedAgain(first + 200)
            comes(again, live)
            await { it.conversationState == ConversationState.RejoinPending }
            shows("in between", unread = 2)

            if (declines) service.declineRejoin(convoId)
            else {
                service.acceptRejoin(convoId)
                await { it.conversationState == ConversationState.Active }
                service.leaveGroup(convoId)
            }
            assertTrue(awaitLeft() > first + 200)
            synced(message("after", base))
            shows("in between", unread = 2)
        }
    }

    @Test
    fun leftHereAndRejoinedOnAnotherDevice() = app(group = Group.MadeByAlice) {
        synced(message("before", System.currentTimeMillis() - 1_000))
        await { it.unreadCount == 1 }
        service.leaveGroup(convoId)
        val left = awaitLeft()
        fixture.insertHomebaseFile(fixture.getConversationFile(convoId)!!.let {
            it.copy(fileMetadata = it.fileMetadata.copy(
                updated = it.fileMetadata.updated.addMilliseconds(10),
                localAppData = it.fileMetadata.localAppData?.copy(tags = emptyList()),
            ))
        })
        synced(addedAgain(left + 100), message("since", left + 200))
        await { it.conversationState == ConversationState.Active && it.exitedAt == null }
        shows("since", unread = 2)
    }

    @Test
    fun aGroupWhoseWholeStateLacksUsIsLeftSinceThen() = app(group = Group.MadeByAlice) {
        arrives(message("before", base))
        await { it.unreadCount == 1 }
        arrives(message(healed(info("Hikers", listOf(alice, OdinId("bob.test")), listOf(alice), of = convoId, creator = alice)), alice, base + 100, convoId))
        await { it.conversationState == ConversationState.Removed && it.exitedAt?.toEpochMilliseconds() == base + 100 }
        synced(message("after", base + 200))
        shows("before", unread = 1)
    }

    @Test
    fun anArchivedGroupWeWereRemovedFromAndAddedToAgain() {
        for (live in listOf(true, false)) app(group = Group.MadeByAlice) {
            arrives(message("before", base))
            await { it.unreadCount == 1 }
            service.archiveConversation(convoId)
            await { it.conversationState == ConversationState.Archived }
            removedByAlice(base + 100, live)
            synced(message("in between", base + 200))
            shows("before", unread = 1)

            val again = addedAgain(base + 300)
            comes(again, live)
            await { it.exitedAt == null }
            shows("in between", unread = 2)
        }
    }

    @Test
    fun aPreviewOfWhatWasSentAfterWeLeftIsNotShownAndGoesFromTheFile() = app(group = Group.MadeByAlice) {
        val before = message("before", base)
        arrives(before)
        await { it.unreadCount == 1 }
        // Another device, which didn't know yet.
        fixture.optimisticWriter.stampConversationLastReadTime(fixture.chatDriveId, convoId, UnixTimeUtc(0)) {
            textPreview("after", base + 200, alice)
        }
        await { it.lastMessage?.text == "after" }
        removedByAlice(base + 100, live = true)
        shows("before", unread = 1)
        readUpTo(base)
        write()
        assertEquals("before", saved()?.lastMessagePreview?.text)
    }

    @Test
    fun aKindFromANewerAppNeverBreaksTheConversation() = app {
        val file = fixture.getConversationFile(convoId)!!
        val content = """{"lastReadTime":7,"latestMessageTimestamp":$base,"lastMessagePreview":{"at":$base,"from":"alice.test","kind":"hologram","text":"x"}}"""
        fixture.insertHomebaseFile(
            file.copy(
                fileMetadata = file.fileMetadata.copy(
                    updated = file.fileMetadata.updated.addMilliseconds(1),
                    localAppData = LocalAppMetadata(content = content),
                ),
            ),
        )
        stream.loadConversation(convoId)
        assertEquals(ConversationState.Active, row.conversationState)
        assertEquals(listOf(me, alice), row.participants)
        assertNull(row.lastMessage)
        assertFalse(row.isKnownEmpty)

        fixture.optimisticWriter.stampConversationDraft(fixture.chatDriveId, convoId, "a draft", UnixTimeUtc(base))
        assertEquals("hologram", saved()?.lastMessagePreview?.kind)
        assertEquals(7, saved()?.lastReadTime?.milliseconds)
    }

    @Test
    fun openingAChatReadBeforePreviewsWereKeptWritesItOnce() = app {
        fixture.optimisticWriter.stampConversationLastReadTime(fixture.chatDriveId, convoId, UnixTimeUtc(base), latestMessageTimestamp = UnixTimeUtc(base))
        await { it.hasHadMessages }
        fixture.insertHomebaseFile(message("read long ago", base))
        val before = fileUpdated()

        stream.onConversationFilled(convoId)
        assertEquals("read long ago", row.lastMessage?.text)
        write()
        assertEquals("read long ago", saved()?.lastMessagePreview?.text)
        assertEquals(before + 1, fileUpdated())
        await { it.storedPreview != null && !it.isMarked }

        stream.onConversationFilled(convoId)
        write()
        assertEquals(before + 1, fileUpdated(), "not at each opening")
    }

    @Test
    fun openingAChatDoesntPutAnOlderMessageOverOneThatJustArrived() = app {
        fixture.insertHomebaseFile(message("older", base))
        // Not in the database: as if it came after that was read.
        fixture.eventBus.emit(BackendEvent.DataEvent.BatchReceived(fixture.chatDriveId, listOf(message("newer", base + 1))))
        await { it.lastMessage?.text == "newer" }

        stream.onConversationFilled(convoId)

        assertEquals("newer", row.lastMessage?.text)
    }

    @Test
    fun aFileReadAgainShowsItsPreviewWithNoMessageHere() = app {
        arrives(message("hello", base))
        await { it.unreadCount == 1 }
        readUpTo(base)
        write()
        val row = ConversationMapper(fixture.credentialsManager, fixture.dbm).mapToBasic(fixture.getConversationFile(convoId)!!)
        assertNull(row.newestMessage)
        assertEquals("hello", row.lastMessage?.text)
        assertEquals(alice, row.lastMessageFrom)
        assertTrue(!row.isKnownEmpty)
    }

    private companion object {
        /** Its constructor isn't visible here; all the list asks is who is signed in. */
        fun signedOutOwner(): OwnerSessionRepository = unwired<OwnerSessionRepository>().also { repository ->
            OwnerSessionRepository::class.java.getDeclaredField("user").apply { isAccessible = true }.set(repository, MutableStateFlow<OwnerSession?>(null))
        }
    }
}
