package id.homebase.chat.services.convo

import id.homebase.api.client.FailureKind
import id.homebase.api.client.contacts.ContactContent
import id.homebase.api.client.contacts.ContactName
import id.homebase.api.client.contacts.ContactsProvider
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.FirstLoad
import id.homebase.api.sync.database.MainIndexMetaHelpers
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** The real list with a real database through a first load ([FirstLoad]), which a test says the state of. */
class ConversationFirstLoadTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")
    private val base = System.currentTimeMillis() + 60_000

    private inner class App(val list: ConversationListHarness) {
        val fixture get() = list.fixture
        val stream get() = list.stream
        val firstLoad get() = list.firstLoad
        val chatGroup: Uuid = Uuid.random()

        /** Every state the list had, in order. */
        val shown = mutableListOf<ConversationsData>()

        /** The names the contacts had when the list first showed its rows: what the list's view model drew them with. */
        @Volatile var namesWhenFirstShown: Map<OdinId, String>? = null

        fun noteShown(data: ConversationsData) = synchronized(shown) {
            if (data.dataReady && namesWhenFirstShown == null) namesWhenFirstShown = list.contacts.names.value
            shown += data
        }

        fun firstShown(): ConversationsData = synchronized(shown) { shown.first { it.dataReady } }

        suspend fun awaitList(settled: (ConversationsData) -> Boolean) = withTimeout(5_000) { stream.conversations.first(settled) }

        suspend fun awaitRow(of: Uuid = chatGroup, settled: (ConversationUiModel) -> Boolean) =
            awaitList { data -> data.items.firstOrNull { it.id == of }?.let(settled) == true }

        suspend fun seedChatGroup(id: Uuid = chatGroup) =
            fixture.seedGroup(id, listOf(alice.domainName, "bob.test"), adminDomains = listOf(alice.domainName), author = alice.domainName)

        /** In the list's memory, as a notification's tap puts it, without the list being shown. */
        suspend fun rowIsLoaded() = stream.loadConversation(chatGroup)

        /** By the sync, which writes without a word. */
        suspend fun synced(file: HomebaseFile) = fixture.insertHomebaseFile(file)

        /** A contact in the contacts drive, as its sync wrote it: nothing has read it yet. */
        suspend fun syncedContact(who: OdinId, name: String) {
            val content = OdinSystemSerializer.serialize(ContactContent(odinId = who.domainName, name = ContactName(displayName = name)))
            val contact = file(Uuid.random(), ContactsProvider.CONTACT_FILE_TYPE, content, sender = null, updated = base)
            val drive = SystemDriveConstants.contactDrive.alias
            MainIndexMetaHelpers.upsertDriveMainIndex(
                fixture.dbm, MainIndexMetaHelpers.HomebaseFileProcessor(fixture.dbm).convertFileHeaderToDriveMainIndexRecord(fixture.testIdentityId, drive, contact),
            )
        }

        /** Holds the database's one lane meanwhile: what needs it waits, what doesn't goes on. */
        suspend fun whileTheDatabaseIsBusy(meanwhile: suspend () -> Unit) {
            val busy = CountDownLatch(1)
            val free = CountDownLatch(1)
            val holder = list.scope.launch {
                fixture.dbm.withWriteTransaction {
                    busy.countDown()
                    free.await()
                }
            }
            withContext(Dispatchers.IO) { busy.await() }
            try {
                meanwhile()
            } finally {
                free.countDown()
            }
            holder.join()
        }

        suspend fun arrives(file: HomebaseFile) = list.arrives(file)

        /** Only hearing it live gives a row this message, and events are taken in one after the other: once the row has it, what came before is done. */
        suspend fun everythingBeforeIsTakenIn() {
            arrives(text())
            awaitRow { it.lastMessage?.text == "hello" }
        }

        fun text() = list.textMessage(chatGroup, "hello", base, from = alice)

        suspend fun progress() = fixture.eventBus.emit(BackendEvent.DriveEvent.Progress(fixture.chatDriveId, 1))

        suspend fun stopped(files: Int, result: BackendEvent.DriveResult) = fixture.eventBus.emit(BackendEvent.DriveEvent.Stopped(fixture.chatDriveId, files, result))
    }

    private fun app(firstLoad: FirstLoad = FirstLoad.Running(awaited = emptySet()), test: suspend App.() -> Unit) = conversationList(me, firstLoad = firstLoad) {
        val app = App(this)
        // Unconfined: it sees each state as it is set, where a collector of its own would only see the last.
        scope.launch(Dispatchers.Unconfined) { stream.conversations.collect { app.noteShown(it) } }
        app.test()
    }

    private val ready = FirstLoad.Ready(listWritten = true)

    // GroupChangesService's, where its scan of the synced status messages got to: written only by a scan of all of them.
    private val scannedUntilKey = Uuid.parse("00000000-0000-0000-0000-0000000b0105")
    private val readyWithoutTheList = FirstLoad.Ready(listWritten = false)

    @Test
    fun whileItRunsTheListShowsNoRowsThoughItsFilesAreIn() = app {
        seedChatGroup()
        rowIsLoaded()
        progress()
        everythingBeforeIsTakenIn()

        assertFalse(stream.conversations.value.dataReady, "its loading state, until the first load is ready")
        assertTrue(synchronized(shown) { shown.none { it.dataReady } })
    }

    @Test
    fun whileItRunsASyncsProgressLoadsNothing() = app {
        val notLoaded = Uuid.random()
        seedChatGroup(notLoaded)
        seedChatGroup()
        rowIsLoaded()
        progress()
        everythingBeforeIsTakenIn()

        assertNull(stream.getConversationById(notLoaded), "opening does the load that counts")
    }

    @Test
    fun onceItIsReadyTheChatGroupStatusMessageCatchUpIsTakenInBeforeTheRowsShow() = app {
        seedChatGroup()
        synced(message(removed(me), alice, base, chatGroup))

        firstLoad.value = ready
        awaitList { it.dataReady }

        val row = firstShown().items.single { it.id == chatGroup }
        assertEquals(ConversationState.Removed, row.conversationState, "the first rows a user sees already know who is out")
        assertEquals(base, row.exitedAt?.toEpochMilliseconds())
        assertFalse(stream.conversations.value.initialSyncFailed)
    }

    @Test
    fun theNamesAreInBeforeTheRowsShow() = app {
        seedChatGroup()
        syncedContact(alice, "Alice Liddell")

        firstLoad.value = ready
        awaitList { it.dataReady }

        assertEquals("Alice Liddell", namesWhenFirstShown?.get(alice), "not her address, even for a moment")
    }

    @Test
    fun aSyncThatStopsWhileTheListOpensIsStillTakenInAsAllOfIt() = app {
        seedChatGroup()
        whileTheDatabaseIsBusy {
            // The opening begins, and waits for the database.
            firstLoad.value = ready
            delay(300)
            // Its sync stops meanwhile: taking that in needs no database, and it leaves the reload to the opening.
            stopped(files = 1, BackendEvent.DriveResult.Completed)
            delay(300)
        }
        awaitList { it.dataReady }

        withTimeout(5_000) { while (fixture.dbm.keyValue.selectByKey(scannedUntilKey) == null) delay(10) }
    }

    @Test
    fun aSyncThatStopsWhileTheOpeningTakesInIsTakenInAgainAsAllOfIt() = app {
        seedChatGroup()
        syncedContact(alice, "Alice Liddell")
        val busy = CountDownLatch(1)
        val free = CountDownLatch(1)
        // The opening reads the names, then looks for a sync that stopped, then takes in. The database is busy from the
        // moment the names are in, so the take-in waits: after the look, before its end.
        list.scope.launch(Dispatchers.Unconfined) {
            list.contacts.names.first { alice in it }
            list.scope.launch {
                fixture.dbm.withWriteTransaction {
                    busy.countDown()
                    free.await()
                }
            }
            busy.await()
        }
        try {
            firstLoad.value = ready
            assertTrue(withContext(Dispatchers.IO) { busy.await(5, TimeUnit.SECONDS) }, "the names are read at the opening")
            delay(300)
            stopped(files = 1, BackendEvent.DriveResult.Completed)
            delay(300)
        } finally {
            free.countDown()
        }
        awaitList { it.dataReady }

        withTimeout(5_000) { while (fixture.dbm.keyValue.selectByKey(scannedUntilKey) == null) delay(10) }
    }

    @Test
    fun withNoChatsTheUnreadTotalIsLiveOnceTheListOpens() = app {
        stopped(files = 0, BackendEvent.DriveResult.Completed)
        firstLoad.value = ready

        awaitList { it.dataReady && it.enrichment.hasUnreadCounts }
        assertEquals(0, withTimeout(5_000) { stream.totalUnreadCount.first() })
    }

    @Test
    fun aRestartWhoseNextSyncIsCutOffBeforeAnyFileKeepsItsRowsMessagesAndCounts() = app {
        seedChatGroup()
        synced(text())
        stopped(files = 0, BackendEvent.DriveResult.Cancelled)
        firstLoad.value = readyWithoutTheList

        val list = awaitList { it.dataReady && it.enrichment.hasLastMessages && it.enrichment.hasUnreadCounts }
        assertEquals(1, list.items.single { it.id == chatGroup }.unreadCount)
        assertEquals(1, withTimeout(5_000) { stream.totalUnreadCount.first() })
    }

    @Test
    fun whileItsSyncStillAsksForTheMessagesARowDoesNotSayItHasNone() = app {
        seedChatGroup()
        firstLoad.value = ready

        val list = awaitList { it.dataReady && it.enrichment.hasUnreadCounts }
        assertFalse(list.enrichment.hasLastMessages)
    }

    @Test
    fun aChatGroupStatusMessageTheNewestBringAgainChangesNothing() = app {
        seedChatGroup()
        val removal = message(removed(me), alice, base, chatGroup)
        synced(removal)
        firstLoad.value = ready
        awaitRow { it.conversationState == ConversationState.Removed }
        val changes = fixture.changesTo(chatGroup)
        val queued = fixture.outboxRowCount()

        synced(removal)
        stopped(files = 2, BackendEvent.DriveResult.Completed)
        awaitList { it.enrichment.hasLastMessages }

        assertEquals(changes, fixture.changesTo(chatGroup))
        assertEquals(queued, fixture.outboxRowCount(), "nothing more to send")
        val row = stream.getConversationById(chatGroup)!!
        assertEquals(ConversationState.Removed, row.conversationState)
        assertEquals(base, row.exitedAt?.toEpochMilliseconds())
    }

    @Test
    fun anIdentityWithNothingInItOpensAtOnceWithItsEmptyState() = app {
        firstLoad.value = ready

        val list = awaitList { it.dataReady }
        assertTrue(list.items.isEmpty())
        assertFalse(list.initialSyncFailed, "though its sync still asks for the messages")
    }

    @Test
    fun theListFailingShowsTryAgainOnceItIsReady() = app {
        stopped(files = 0, BackendEvent.DriveResult.Aborted("Sync failed", FailureKind.Network))
        firstLoad.value = readyWithoutTheList

        val list = awaitList { it.dataReady }
        assertTrue(list.items.isEmpty())
        assertTrue(list.initialSyncFailed)
    }

    @Test
    fun aSyncThatEndsWhileItRunsDoesNotOpenTheList() = app {
        seedChatGroup()
        rowIsLoaded()
        stopped(files = 0, BackendEvent.DriveResult.Aborted("Sync failed", FailureKind.Network))
        everythingBeforeIsTakenIn()
        assertFalse(stream.conversations.value.dataReady)

        firstLoad.value = readyWithoutTheList
        assertFalse(awaitList { it.dataReady }.initialSyncFailed, "there are rows to show")
    }

    @Test
    fun cutOffTheListShowsWhatItHas() = app {
        seedChatGroup()
        stopped(files = 1, BackendEvent.DriveResult.Cancelled)
        firstLoad.value = readyWithoutTheList

        awaitRow { it.conversationState == ConversationState.Active }
        assertTrue(awaitList { it.dataReady }.items.isNotEmpty())
    }

    @Test
    fun aSyncThatStoppedBeforeTheListOpenedIsLoadedWhenItOpens() = app {
        seedChatGroup()
        rowIsLoaded()
        stopped(files = 1, BackendEvent.DriveResult.Completed)
        everythingBeforeIsTakenIn()
        assertFalse(stream.conversations.value.enrichment.hasLastMessages, "held, the sync's end is only noted")

        firstLoad.value = ready

        val list = awaitList { it.dataReady && it.enrichment.hasLastMessages && it.enrichment.hasUnreadCounts }
        assertEquals(1, list.items.single { it.id == chatGroup }.unreadCount)
    }

    @Test
    fun rowsTheDeviceHadAtTheSessionsStartShowAtOnceThoughAFirstLoadAlreadyRuns() = app {
        seedChatGroup()
        stream.runInitialLoad(atStart = true)

        assertTrue(stream.conversations.value.dataReady, "a restart after a first load that was cut off shows the chats it has")
        assertEquals(listOf(chatGroup), stream.conversations.value.items.map { it.id })

        synced(list.textMessage(chatGroup, "later", base, from = alice))
        stopped(files = 1, BackendEvent.DriveResult.Completed)
        awaitRow { it.lastMessage?.text == "later" }
        assertEquals(FirstLoad.Running(awaited = emptySet()), firstLoad.value, "nor is it held after: the sync's end is loaded at once")
    }

    @Test
    fun aListOpenFromTheStartKeepsItsRowsLastMessagesWhenTheFirstLoadIsReady() = app {
        seedChatGroup()
        synced(text())
        syncedContact(alice, "Alice Liddell")
        stream.runInitialLoad(atStart = true)
        assertTrue(stream.conversations.value.enrichment.hasLastMessages)

        firstLoad.value = ready
        // The opening's load takes the rows' enrichment with it, and its last step puts the unread counts back.
        awaitList { !it.enrichment.hasUnreadCounts }
        val opened = awaitList { it.enrichment.hasUnreadCounts }

        assertTrue(opened.enrichment.hasLastMessages, "though the sync that wrote the list still asks for the newest")
        assertEquals("hello", opened.items.single { it.id == chatGroup }.lastMessage?.text)
    }

    @Test
    fun aListThatFoundNoRowsAtTheSessionsStartIsHeld() = app {
        stream.runInitialLoad(atStart = true)
        assertFalse(stream.conversations.value.dataReady)

        seedChatGroup()
        rowIsLoaded()
        progress()
        everythingBeforeIsTakenIn()
        assertFalse(stream.conversations.value.dataReady)

        firstLoad.value = ready
        awaitList { it.dataReady }
    }

    @Test
    fun rowsThatShowedBeforeAFirstLoadBeganStay() = app(FirstLoad.NotOne) {
        seedChatGroup()
        progress()
        awaitList { it.dataReady }

        firstLoad.value = FirstLoad.Running(awaited = emptySet())
        stopped(files = 1, BackendEvent.DriveResult.Completed)
        firstLoad.value = ready
        awaitList { it.enrichment.hasLastMessages }

        assertTrue(synchronized(shown) { shown.dropWhile { !it.dataReady }.all { it.dataReady } }, "a list that is open doesn't close again")
    }

    @Test
    fun afterASignOutTheNextFirstLoadHoldsTheListAgain() = app {
        seedChatGroup()
        firstLoad.value = ready
        awaitList { it.dataReady }

        firstLoad.value = FirstLoad.NotOne
        stream.reset()
        firstLoad.value = FirstLoad.Running(awaited = emptySet())
        rowIsLoaded()
        progress()
        everythingBeforeIsTakenIn()
        assertFalse(stream.conversations.value.dataReady)

        firstLoad.value = ready
        awaitList { it.dataReady }
    }

    @Test
    fun aListLoadedAnewOnceTheFirstLoadIsReadyWaitsAsWithoutOne() = app {
        seedChatGroup()
        firstLoad.value = ready
        awaitList { it.dataReady }

        stream.reset()
        assertFalse(stream.conversations.value.dataReady)
        progress()
        awaitList { it.dataReady }
    }
}
