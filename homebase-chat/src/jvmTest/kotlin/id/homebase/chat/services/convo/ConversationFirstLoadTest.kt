package id.homebase.chat.services.convo

import id.homebase.api.client.FailureKind
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.common.OdinId
import id.homebase.api.sync.FirstLoad
import id.homebase.chat.data.ConversationState
import id.homebase.chat.data.ConversationUiModel
import id.homebase.chat.services.ChatProtocol
import id.homebase.chat.services.testContactService
import id.homebase.chat.services.testOwnerSessionRepository
import id.homebase.chat.unwired
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** The real list with a real database through a first load ([FirstLoad]), which a test says the state of. */
class ConversationFirstLoadTest {

    private val me = OdinId("owner.test")
    private val alice = OdinId("alice.test")
    private val base = System.currentTimeMillis() + 60_000

    private inner class App(val fixture: ConversationServiceTestFixture, val stream: ConversationStream, val firstLoad: MutableStateFlow<FirstLoad>) {
        val chatGroup: Uuid = Uuid.random()

        /** Every state the list had, in order. */
        val shown = mutableListOf<ConversationsData>()

        fun firstShown(): ConversationsData = synchronized(shown) { shown.first { it.dataReady } }

        suspend fun awaitList(settled: (ConversationsData) -> Boolean) = withTimeout(5_000) { stream.conversations.first(settled) }

        suspend fun awaitRow(settled: (ConversationUiModel) -> Boolean) = awaitList { data -> data.items.firstOrNull { it.id == chatGroup }?.let(settled) == true }

        suspend fun seedChatGroup() = fixture.seedGroup(chatGroup, listOf(alice.domainName, "bob.test"), adminDomains = listOf(alice.domainName), author = alice.domainName)

        /** In the list's memory, as a notification's tap puts it, without the list being shown. */
        suspend fun rowIsLoaded() = stream.loadConversation(chatGroup)

        /** By the sync, which writes without a word. */
        suspend fun synced(file: HomebaseFile) = fixture.insertHomebaseFile(file)

        suspend fun arrives(file: HomebaseFile) {
            fixture.insertHomebaseFile(file)
            fixture.eventBus.emit(BackendEvent.DataEvent.BatchReceived(fixture.chatDriveId, listOf(file)))
        }

        fun textFrom(alice: OdinId, at: Long) = file(
            Uuid.random(), ChatProtocol.MessageFileType, content = """{"message":"hello"}""", sender = alice, updated = at, groupId = chatGroup, userDate = at,
        )

        suspend fun progress() = fixture.eventBus.emit(BackendEvent.DriveEvent.Progress(fixture.chatDriveId, 1))

        suspend fun stopped(files: Int, result: BackendEvent.DriveResult) = fixture.eventBus.emit(BackendEvent.DriveEvent.Stopped(fixture.chatDriveId, files, result))
    }

    private fun app(firstLoad: FirstLoad = FirstLoad.Running, test: suspend App.() -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val fixture = ConversationServiceTestFixture(me.domainName)
        try {
            val state = MutableStateFlow(firstLoad)
            lateinit var stream: ConversationStream
            fixture.build(scope = scope, participantLookup = {
                stream = ConversationStream(
                    credentialsManager = fixture.credentialsManager,
                    contactService = testContactService(fixture.dbm, fixture.credentialsManager, fixture.eventBus, scope),
                    ownerSessionRepository = testOwnerSessionRepository(session = null),
                    dbm = fixture.dbm,
                    eventBus = fixture.eventBus,
                    scope = scope,
                    shareCacheWriter = unwired(),
                    imageLoader = unwired(),
                    cacheStorage = unwired(),
                    optimisticWriter = fixture.optimisticWriter,
                    optionalDriveActivation = unwired(),
                    groupChanges = fixture.groupChanges,
                    firstLoad = state,
                )
                stream
            })
            val app = App(fixture, stream, state)
            // Unconfined: it sees each state as it is set, where a collector of its own would only see the last.
            scope.launch(Dispatchers.Unconfined) { stream.conversations.collect { synchronized(app.shown) { app.shown += it } } }
            try {
                app.test()
            } finally {
                // Before the database closes under what still runs: that would fail whichever test comes next.
                scope.coroutineContext.job.cancelAndJoin()
            }
        } finally {
            scope.cancel()
            fixture.close()
        }
    }

    @Test
    fun whileItRunsTheListShowsNoRowsThoughItsFilesAreIn() = app {
        seedChatGroup()
        rowIsLoaded()
        progress()
        // A message heard live is taken in after the progress: once its row has it, the progress has had its say.
        arrives(textFrom(alice, base))
        awaitRow { it.lastMessage?.text == "hello" }

        assertFalse(stream.conversations.value.dataReady, "its loading state, until the first load is ready")
        assertTrue(synchronized(shown) { shown.none { it.dataReady } })
    }

    @Test
    fun onceItIsReadyTheChatGroupStatusMessageCatchUpIsTakenInBeforeTheRowsShow() = app {
        seedChatGroup()
        synced(message(removed(me), alice, base, chatGroup))

        firstLoad.value = FirstLoad.Ready(listWritten = true)
        awaitList { it.dataReady }

        val row = firstShown().items.single { it.id == chatGroup }
        assertEquals(ConversationState.Removed, row.conversationState, "the first rows a user sees already know who is out")
        assertEquals(base, row.exitedAt?.toEpochMilliseconds())
        assertFalse(stream.conversations.value.initialSyncFailed)
    }

    @Test
    fun aChatGroupStatusMessageTheNewestBringAgainChangesNothing() = app {
        seedChatGroup()
        val removal = message(removed(me), alice, base, chatGroup)
        synced(removal)
        firstLoad.value = FirstLoad.Ready(listWritten = true)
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
        firstLoad.value = FirstLoad.Ready(listWritten = true)

        val list = awaitList { it.dataReady }
        assertTrue(list.items.isEmpty())
        assertFalse(list.initialSyncFailed, "though its sync still asks for the messages")
    }

    @Test
    fun theListFailingShowsTryAgainOnceItIsReady() = app {
        stopped(files = 0, BackendEvent.DriveResult.Aborted("Sync failed", FailureKind.Network))
        firstLoad.value = FirstLoad.Ready(listWritten = false)

        val list = awaitList { it.dataReady }
        assertTrue(list.items.isEmpty())
        assertTrue(list.initialSyncFailed)
    }

    @Test
    fun aSyncThatEndsWhileItRunsDoesNotOpenTheList() = app {
        seedChatGroup()
        // The list's files are in: they are loaded, and held back.
        progress()
        awaitRow { true }
        stopped(files = 0, BackendEvent.DriveResult.Aborted("Sync failed", FailureKind.Network))
        // Only hearing it live gives the row this message, and that comes after the sync's end is taken in.
        arrives(textFrom(alice, base))
        awaitRow { it.lastMessage?.text == "hello" }
        assertFalse(stream.conversations.value.dataReady)

        firstLoad.value = FirstLoad.Ready(listWritten = false)
        assertFalse(awaitList { it.dataReady }.initialSyncFailed, "there are rows to show")
    }

    @Test
    fun cutOffTheListShowsWhatItHas() = app {
        seedChatGroup()
        stopped(files = 1, BackendEvent.DriveResult.Cancelled)
        firstLoad.value = FirstLoad.Ready(listWritten = false)

        awaitRow { it.conversationState == ConversationState.Active }
        assertTrue(awaitList { it.dataReady }.items.isNotEmpty())
    }

    @Test
    fun aSyncThatEndedBeforeTheListOpenedStillGivesItsRowsTheirMessages() = app {
        seedChatGroup()
        synced(textFrom(alice, base))
        stopped(files = 2, BackendEvent.DriveResult.Completed)
        awaitList { it.enrichment.hasLastMessages && it.enrichment.hasUnreadCounts }
        assertFalse(stream.conversations.value.dataReady, "held back with the rows")

        firstLoad.value = FirstLoad.Ready(listWritten = true)

        val list = awaitList { it.dataReady && it.enrichment.hasLastMessages && it.enrichment.hasUnreadCounts }
        assertEquals(1, list.items.single { it.id == chatGroup }.unreadCount)
    }

    @Test
    fun rowsThatShowedBeforeAFirstLoadBeganStay() = app(FirstLoad.NotOne) {
        seedChatGroup()
        progress()
        awaitList { it.dataReady }

        firstLoad.value = FirstLoad.Running
        stopped(files = 1, BackendEvent.DriveResult.Completed)
        awaitList { it.enrichment.hasLastMessages }

        assertTrue(synchronized(shown) { shown.dropWhile { !it.dataReady }.all { it.dataReady } }, "a list that is open doesn't close again")
    }

    @Test
    fun afterASignOutTheNextFirstLoadHoldsTheListAgain() = app {
        seedChatGroup()
        firstLoad.value = FirstLoad.Ready(listWritten = true)
        awaitList { it.dataReady }

        firstLoad.value = FirstLoad.NotOne
        stream.reset()
        firstLoad.value = FirstLoad.Running
        rowIsLoaded()
        progress()
        arrives(textFrom(alice, base))
        awaitRow { it.lastMessage?.text == "hello" }
        assertFalse(stream.conversations.value.dataReady)

        firstLoad.value = FirstLoad.Ready(listWritten = true)
        awaitList { it.dataReady }
    }

    @Test
    fun aListLoadedAnewOnceTheFirstLoadIsReadyWaitsAsWithoutOne() = app {
        seedChatGroup()
        firstLoad.value = FirstLoad.Ready(listWritten = true)
        awaitList { it.dataReady }

        stream.reset()
        assertFalse(stream.conversations.value.dataReady)
        progress()
        awaitList { it.dataReady }
    }
}
