package id.homebase.chat.services.convo

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import id.homebase.api.chat.GROUP_CHANGES_FILE_TYPE
import id.homebase.api.chat.GroupChanges
import id.homebase.api.chat.Since
import id.homebase.api.chat.groupChangesUniqueId
import id.homebase.api.chat.toFileContent
import id.homebase.api.client.FailureKind
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.XorIdUtil
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** What the list is refreshed with was read from the database a while ago: a row that changed since keeps its change. */
class ConversationListRefreshTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")
    private val base = System.currentTimeMillis() + 60_000

    private fun ConversationListHarness.row(id: Uuid): ConversationUiModel? = stream.getConversationById(id)

    private fun ConversationListHarness.hello(id: Uuid, text: String = "hello", at: Long) = textMessage(id, text, at, alice)

    private suspend fun ConversationListHarness.hasFiles(vararg files: HomebaseFile) = files.forEach { fixture.insertHomebaseFile(it) }

    private suspend fun ConversationListHarness.loads() = stream.runInitialLoad(atStart = false)

    @Test
    fun aChatAddedWhileTheChatsAreReadStays() = whileTheListIsRefreshed(
        meanwhile = { arrives(conversationFile(it, base)) },
        right = { it != null },
    )

    @Test
    fun aChatTakenOutWhileTheChatsAreReadStaysAway() = whileTheListIsRefreshed(
        before = { hasFiles(conversationFile(it, base)) },
        meanwhile = {
            fixture.removeConversationFile(it)
            stream.removeConversation(it)
        },
        right = { it == null },
    )

    @Test
    fun aMessageThatArrivesWhileTheLastOnesAreReadStaysTheLast() = whileTheListIsRefreshed(
        before = { hasFiles(conversationFile(it, base), hello(it, "older", at = base + 1)) },
        meanwhile = { arrives(hello(it, "newest", at = base + 2)) },
        right = { it?.lastMessage?.text == "newest" },
    )

    /** [next] is heard, and its row has it, while a [count] asked for before waits for the database; back once that is done. */
    private suspend fun ConversationListHarness.isHeardWhileCounting(next: HomebaseFile, count: suspend () -> Unit) {
        lateinit var counting: Job
        whileTheDatabaseIsBusy {
            // Undispatched: the count has begun before the message comes.
            counting = scope.launch(start = CoroutineStart.UNDISPATCHED) { count() }
            hears(next)
            awaitList { it.row(next.fileMetadata.appData.groupId!!)?.latestMessageTimestamp?.toEpochMilliseconds() == next.sqlUserDateMs() }
            assertTrue(counting.isActive)
            scope.launch { hasFiles(next) }
        }
        counting.join()
    }

    @Test
    fun aMessageThatArrivesWhileTheUnreadAreCountedStaysCounted() = conversationList(me) {
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base))
        loads()
        isHeardWhileCounting(hello(chat, at = base + 1)) { stream.enrichAllConversationsWithUnreadCounts("test") }
        assertEquals(1, row(chat)?.unreadCount)
    }

    @Test
    fun aMessageThatArrivesWhileTheChatIsReadStaysCounted() = conversationList(me) {
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base), hello(chat, at = base + 1))
        loads()
        fixture.dbm.chatReadCount.upsertLastReadTime(chat, UnixTimeUtc(base + 1))
        isHeardWhileCounting(hello(chat, at = base + 2)) { stream.advancedLastRead(chat, Instant.fromEpochMilliseconds(base + 1)) }
        val read = row(chat)!!
        assertTrue(read.dirty)
        assertEquals(base + 1, read.lastRead.toEpochMilliseconds())
        assertTrue(read.unreadCount > 0)
        awaitList { it.row(chat)?.unreadCount == 1 }
    }

    @Test
    fun aChatWhoseFileIsGoneLeavesAtTheNextLoad() = conversationList(me) {
        val (gone, stays) = List(2) { Uuid.random() }
        hasFiles(conversationFile(gone, base), conversationFile(stays, base))
        loads()
        assertEquals(setOf(gone, stays), stream.conversations.value.items.map { it.id }.toSet())

        fixture.removeConversationFile(gone)
        loads()
        assertEquals(listOf(stays), stream.conversations.value.items.map { it.id })
    }

    @Test
    fun aChatLoadedOnItsOwnCountsTheMessagesItAlreadyHas() = conversationList(me) {
        loads()
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base), hello(chat, at = base + 1), hello(chat, at = base + 2))
        stream.loadConversation(chat)
        awaitList { it.row(chat)?.unreadCount == 2 }
    }

    @Test
    fun aChatPinnedWhileTheChatsAreReadStaysPinned() = whileTheListIsRefreshed(
        before = { hasFiles(conversationFile(it, base)) },
        meanwhile = { arrives(conversationFile(it, base + 1, localTags = listOf(ChatProtocol.ConversationPinnedTag))) },
        right = { it!!.isPinned },
    )

    @Test
    fun aGroupThatRemovesUsWhileTheChatsAreReadStaysLeft() = whileTheListIsRefreshed(
        before = { fixture.seedGroup(it, listOf(alice.domainName, "bob.test"), adminDomains = listOf(alice.domainName), author = alice.domainName) },
        meanwhile = { arrives(message(removed(me), alice, base, it)) },
        right = { it?.conversationState == ConversationState.Removed },
    )

    @Test
    fun theRealFileThatComesWhileItsStandInIsReadStays() = whileTheListIsRefreshed(
        before = { fixture.optimisticWriter.writeLocalOnlyConversationPlaceholder(fixture.chatDriveId, it, listOf(me, alice), isGroup = false) },
        meanwhile = { arrives(conversationFile(it, base, localTags = listOf(ChatProtocol.ConversationPinnedTag))) },
        right = { it!!.isPinned },
    )

    /** Each reads for itself: what one puts in the list isn't newer than what the other reads. */
    @Test
    fun twoLoadsAtOnceEndWithTheNewestFile() = whileTheListIsRefreshed(
        before = { hasFiles(conversationFile(it, base)) },
        refresh = {
            hasFiles(conversationFile(it, base + 1, localTags = listOf(ChatProtocol.ConversationPinnedTag)))
            loads()
        },
        meanwhile = {
            hasFiles(conversationFile(it, base + 2))
            loads()
        },
        right = { it?.isPinned == false },
    )

    /** What changed in a group is in a file of its own: the time of the chat's own file stays. */
    @Test
    fun twoLoadsAtOnceEndWithTheNewestChangeOfAGroup() {
        suspend fun named(group: Uuid, name: String, at: Long) = file(
            groupChangesUniqueId(group), GROUP_CHANGES_FILE_TYPE, GroupChanges(name = Since(at, name)).toFileContent(), me, at, tags = listOf(group),
        )
        whileTheListIsRefreshed(
            before = { fixture.seedGroup(it, listOf(alice.domainName)) },
            refresh = {
                hasFiles(named(it, "first", base))
                loads()
            },
            meanwhile = {
                hasFiles(named(it, "second", base + 1))
                loads()
            },
            right = { it?.name == "second" },
        )
    }

    @Test
    fun aLoadThatStartsWhileAnotherReadsEndsWithWhatIsOnDisk() = conversationList(me) {
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base))
        loads()
        lateinit var loading: List<Job>
        whileTheDatabaseIsBusy {
            val first = scope.launch(start = CoroutineStart.UNDISPATCHED) { loads() }
            val second = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                hasFiles(conversationFile(chat, base + 1, localTags = listOf(ChatProtocol.ConversationPinnedTag)))
                loads()
            }
            loading = listOf(first, second)
            assertTrue(loading.all { it.isActive })
        }
        loading.joinAll()
        assertEquals(true, row(chat)?.isPinned)
    }

    @Test
    fun aChangeHeardDuringTheLoadThatFindsItsChatStays() = whileTheListIsRefreshed(
        refresh = {
            hasFiles(conversationFile(it, base))
            loads()
        },
        meanwhile = { arrives(conversationFile(it, base + 1, localTags = listOf(ChatProtocol.ConversationPinnedTag))) },
        right = { it!!.isPinned },
    )

    @Test
    fun aChatWhoseFirstMessageIsHeardWhileItsFileIsReadHasItsName() = whileTheListIsRefreshed(
        refresh = {
            hasFiles(conversationFile(it, base))
            loads()
        },
        meanwhile = { arrives(hello(it, at = base + 1)) },
        right = { it?.name == alice.domainName },
    )

    @Test
    fun aChatWhoseFileIsWrittenWhileTheChatsAreReadStays() = whileTheListIsRefreshed(
        refresh = { id ->
            hears(conversationFile(id, base))
            awaitList { it.row(id) != null }
            loads()
        },
        meanwhile = {
            fixture.optimisticWriter.writeLocalOnlyConversationPlaceholder(fixture.chatDriveId, it, listOf(me, alice), isGroup = false)
            stream.loadConversation(it)
        },
        right = { it != null },
    )

    @Test
    fun aFileThatIsPutBackStaysBackAfterALoad() = conversationList(me) {
        val chat = Uuid.random()
        arrives(conversationFile(chat, base + 1, localTags = listOf(ChatProtocol.ConversationPinnedTag)))
        awaitList { it.row(chat)?.isPinned == true }
        fixture.removeConversationFile(chat)
        arrives(conversationFile(chat, base))
        awaitList { it.row(chat)?.isPinned == false }
        loads()
        assertEquals(false, row(chat)?.isPinned)
    }

    @Test
    fun aStandInWrittenToBeforeTheListHasItIsShown() = conversationList(me) {
        val chat = XorIdUtil.getNewXorId(me.domainName, alice.domainName)
        arrives(conversationFile(chat, base, localTags = listOf(ChatProtocol.ConversationArchivedTag)))
        awaitList { it.row(chat)?.conversationState == ConversationState.Archived }
        fixture.removeConversationFile(chat)
        fixture.optimisticWriter.writeLocalOnlyConversationPlaceholder(fixture.chatDriveId, chat, listOf(me, alice), isGroup = false)
        service.updateLocalDraft(chat, "typed")
        takesInWhatCame()
        assertEquals(ConversationState.Active to "typed", row(chat)?.let { it.conversationState to it.draft })
    }

    @Test
    fun aBusyChatAtAStartNeverShowsLessThanWasCounted() = conversationList(me) {
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base), *Array(3) { hello(chat, at = base + 1 + it) })
        stream.loadConversation(chat)
        for ((i, trigger) in listOf("ColdLoad", "RecountRaced").withIndex()) {
            isHeardWhileCounting(hello(chat, at = base + 10 + i)) { stream.enrichAllConversationsWithUnreadCounts(trigger) }
            assertTrue(row(chat)!!.unreadCount >= 3, "${row(chat)?.unreadCount} at $trigger")
        }
        awaitList { it.row(chat)?.unreadCount == 5 }
    }

    /** Another device's read is in the database before the row has it. */
    @Test
    fun aChatReadElsewhereThatGetsAMessageDuringTheCountShowsThatOne() = conversationList(me) {
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base), *Array(3) { hello(chat, at = base + 1 + it) })
        loads()
        assertEquals(3, row(chat)?.unreadCount)
        fixture.dbm.chatReadCount.upsertLastReadTime(chat, UnixTimeUtc(base + 3))
        isHeardWhileCounting(hello(chat, at = base + 10)) { stream.enrichAllConversationsWithUnreadCounts("test") }
        assertEquals(1, row(chat)?.unreadCount)
    }

    @Test
    fun theProgressOfASyncLoadsNothingOnceTheStartHas() = conversationList(me) {
        hasFiles(conversationFile(Uuid.random(), base))
        val loads = logged {
            lateinit var starting: Job
            whileTheDatabaseIsBusy {
                starting = scope.launch(start = CoroutineStart.UNDISPATCHED) { loads() }
                fixture.eventBus.emit(BackendEvent.DriveEvent.Progress(fixture.chatDriveId, 1))
                delay(500)
            }
            starting.join()
            takesInWhatCame()
        }.count { it.startsWith(LOADED) }
        assertEquals(1, loads)
        assertTrue(stream.conversations.value.enrichment.hasUnreadCounts)
    }

    @Test
    fun aSyncThatWasCutOffAfterItWroteIsCounted() = conversationList(me) {
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base))
        loads()
        hasFiles(hello(chat, at = base + 1))
        stopped(BackendEvent.DriveResult.Aborted("Sync failed", FailureKind.Network), files = 1)
        awaitList { it.row(chat)?.unreadCount == 1 }
    }

    @Test
    fun aSyncThatWroteNothingIsNotCounted() = conversationList(me) {
        loads()
        assertEquals(0, logged {
            stopped(BackendEvent.DriveResult.Completed, files = 0)
            delay(1_500)
        }.counts())
    }

    /** As a draft that is saved does, which read the file before our server took the deletion. */
    @Test
    fun aFileFromBeforeTheDeletionLeavesTheChatDeleted() = conversationList(me) {
        val chat = Uuid.random()
        arrives(conversationFile(chat, base))
        val older = fileWith(chat, ArchivalStatus.None, at = base + 1)
        arrives(fileWith(chat, ArchivalStatus.Removed, at = base + 2))
        awaitList { it.row(chat)?.conversationState == ConversationState.Deleted }

        hears(older)
        takesInWhatCame()
        assertEquals(ConversationState.Deleted, row(chat)?.conversationState)
    }

    @Test
    fun anOlderFileThatChangesNothingAsksForNoCount() = conversationList(me) {
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base))
        val older = fileWith(chat, ArchivalStatus.None, at = base + 1)
        hasFiles(fileWith(chat, ArchivalStatus.Removed, at = base + 2))
        loads()
        assertEquals(0, logged {
            hears(older)
            delay(1_500)
        }.counts())
    }

    @Test
    fun theMessageOfAChatThatIsNotHereIsCounted() = conversationList(me) {
        stream.onRecoverConversation = { id, author -> service.recoverConversation(id, author) }
        loads()
        val chat = XorIdUtil.getNewXorId(me.domainName, alice.domainName)
        arrives(hello(chat, at = base))
        awaitList { it.row(chat)?.unreadCount == 1 }
    }

    /** It is back before the first count puts its numbers in the list, and that count read the database before the message. */
    @Test
    fun aDeletedChatThatIsBackDuringTheFirstCountIsCountedAgain() {
        repeat(10) {
            conversationList(me) {
                val (chat, group) = List(2) { Uuid.random() }
                arrives(conversationFile(chat, base))
                arrives(fileWith(chat, ArchivalStatus.Removed, at = base + 1))
                // Mentions are looked for after the counting: that takes a while for many messages.
                fixture.seedGroup(group, listOf(alice.domainName))
                stream.loadConversation(group)
                repeat(300) { hasFiles(hello(group, at = base + it)) }
                awaitList { it.row(chat)?.conversationState == ConversationState.Deleted }
                whileTheDatabaseIsBusy {
                    // Undispatched: the count is the first to get the database.
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { stream.enrichAllConversationsWithUnreadCounts("test") }
                    scope.launch {
                        hasFiles(hello(chat, at = base + 2))
                        arrives(fileWith(chat, ArchivalStatus.None, at = base + 3))
                    }
                }
                awaitList { it.row(chat)?.conversationState == ConversationState.Active && it.enrichment.hasUnreadCounts }
                awaitList { it.row(chat)?.unreadCount == 1 }
            }
        }
    }

    @Test
    fun aNumberThatIsStillThereIsNotLoggedAsGone() = conversationList(me) {
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base))
        loads()
        hears(hello(chat, at = base + 1))
        awaitList { it.row(chat)?.unreadCount == 1 }
        val log = logged { isHeardWhileCounting(hello(chat, at = base + 2)) { stream.enrichAllConversationsWithUnreadCounts("test") } }
        assertEquals(1, row(chat)?.unreadCount)
        assertTrue(log.counts() > 0)
        assertEquals(emptyList(), log.filter { it.startsWith(GONE) })
    }

    /** What is logged of loads and counts. */
    private suspend fun logged(during: suspend (Collection<String>) -> Unit): List<String> {
        val messages = ConcurrentLinkedQueue<String>()
        val writers = Logger.config.logWriterList
        Logger.addLogWriter(object : LogWriter() {
            override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
                if (listOf(LOADED, COUNTED, GONE).any(message::startsWith)) messages += message
            }
        })
        try {
            during(messages)
        } finally {
            Logger.setLogWriters(writers)
        }
        return messages.toList()
    }

    private fun Collection<String>.counts() = count { it.startsWith(COUNTED) }

    @Test
    fun messagesThatCrossOneCountAfterTheOtherAreAllCountedAndThenItEnds() = conversationList(me) {
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base))
        loads()
        logged { log ->
            for (i in 1..3) isHeardWhileCounting(hello(chat, at = base + i)) { stream.enrichAllConversationsWithUnreadCounts("test") }
            withTimeout(30_000) {
                do {
                    val before = log.counts()
                    // Longer than it waits before the next count.
                    delay(1_500)
                } while (log.counts() != before || before == 3)
            }
        }
        assertEquals(3, row(chat)?.unreadCount)
    }

    /** The count has it already, and it is added on top; the next count puts that right, also when this one was a second try. */
    @Test
    fun aMessageSavedBeforeTheCountAndHeardDuringItIsCountedOnceInTheEnd() = conversationList(me) {
        val chat = Uuid.random()
        hasFiles(conversationFile(chat, base))
        loads()
        logged { log ->
            isHeardWhileCounting(hello(chat, at = base + 1)) { stream.enrichAllConversationsWithUnreadCounts("test") }
            val next = hello(chat, at = base + 2)
            hasFiles(next)
            whileTheDatabaseIsBusy {
                // By then the second try waits for the database; if not, it simply counts it once.
                delay(2_000)
                hears(next)
                awaitList { it.row(chat)?.latestMessageTimestamp?.toEpochMilliseconds() == base + 2 }
            }
            withTimeout(30_000) { while (log.counts() < 2) delay(5) }
        }
        awaitList { it.row(chat)?.unreadCount == 2 }
    }

    private companion object {
        const val LOADED = "loadBasicConversations query="
        const val COUNTED = "enrichAllConversationsWithUnreadCounts="
        const val GONE = "badge-disappeared"
    }
}
