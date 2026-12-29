package id.homebase.api.sync

import id.homebase.api.client.drives.QueryBatchCollectionRequest
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.database.CursorStorage
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.createInMemoryDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

private const val LIST = "chat: list"
private const val STATUS_MESSAGES = "chat: chat group status message catch-up"
private const val NEWEST = "chat: newest"
private const val CATCH_UP = "chat: drive sync catch-up"
private const val CONTACTS = "contacts"
private const val PROFILE = "profile"
private const val STICKERS = "stickers"
private const val PHOTOS = "photos"
private const val FEED = "feed"
private const val PEERS = "a peer's"
private const val VAULT = "vault"

/** [DriveSyncManager.firstLoad] in the manager: what makes a session one, what it waits for, and what waits for it. */
class DriveSyncFirstLoadTest {

    private val chat = Uuid.random()
    private val contacts = Uuid.random()
    private val profile = Uuid.random()
    private val stickers = Uuid.random()
    private val photos = Uuid.random()
    private val feed = Uuid.random()
    private val peers = Uuid.random()
    private val vault = Uuid.random()
    private val names = mapOf(
        chat to CATCH_UP, contacts to CONTACTS, profile to PROFILE, stickers to STICKERS, photos to PHOTOS, feed to FEED, peers to PEERS, vault to VAULT,
    )

    /** Chat, Contacts and Profile on every device, as in the app; Contacts', Profile's and Photos' drives are their apps'. */
    private inner class App(
        val scope: TestScope,
        val db: DatabaseManager,
        private val toMount: List<Uuid>,
        signedOut: Set<Uuid>,
        private val syncedOnceOpened: Set<Uuid>,
    ) {
        val asked = MutableStateFlow(emptyList<String>())
        val held = MutableStateFlow(emptySet<String>())
        val failing = MutableStateFlow(emptySet<String>())
        val signedOutNow = MutableStateFlow(signedOut)

        private val engine = MockEngine { request ->
            val path = request.url.encodedPath
            val collection = if (isCollectionPath(request)) request.sent<QueryBatchCollectionRequest>() else null
            val drives = when {
                collection != null -> collection.queries.map { names.getValue(it.driveId) }
                chat.toString() in path -> listOf(request.sent<QueryBatchRequest>().chatRequest())
                else -> listOf(names.entries.single { it.key.toString() in path }.value)
            }
            asked.update { it + drives }
            held.first { now -> drives.none { it in now } }
            when {
                drives.any { it in failing.value } -> respond("", HttpStatusCode.InternalServerError)
                collection != null -> respond(collectionBody(*collection.queries.map { sectionJson(it.name) }.toTypedArray()), HttpStatusCode.OK)
                else -> respond(emptyOkBody(), HttpStatusCode.OK)
            }
        }

        private fun QueryBatchRequest.chatRequest() = when {
            queryParams.fileType == listOf(8888) -> LIST
            queryParams.dataType == listOf(202) -> STATUS_MESSAGES
            resultOptionsRequest.ordering == QueryBatchSortOrder.NewestFirst -> NEWEST
            else -> CATCH_UP
        }

        private val ofApps = setOf(contacts, profile, photos)
        lateinit var manager: DriveSyncManager

        suspend fun mount(): App {
            val credentials = buildCredentials()
            val appQuery = DriveQueryProvider(HttpClient(engine), credentials)
            manager = buildManager(
                db, credentials, EventBus(), scope.backgroundScope,
                mandatoryDrives = (listOf(chat) + toMount.filter { it == contacts || it == profile }).associateWith { names.getValue(it) },
                mockEngine = engine,
                driveSyncPolicies = mapOf(chat to DriveSyncPolicy(freshStart(8888))),
                appQuery = { if (it in ofApps) appQuery else null },
                appSignedIn = { it !in signedOutNow.value },
                syncedOnceOpened = syncedOnceOpened,
                firstLoadOf = chat,
                firstLoadAlso = setOf(chat, contacts, profile, stickers),
            )
            scope.runCurrent()
            manager.ensureMandatoryMounted()
            toMount.filter { it != contacts && it != profile }.forEach { mountLate(it) }
            return this
        }

        suspend fun mountLate(drive: Uuid) = manager.mountDrive(drive, names.getValue(drive), ownerOdinId = OdinId("peer.test").takeIf { drive == peers })

        suspend fun start(): App {
            manager.start()
            scope.runCurrent()
            return this
        }

        fun hold(vararg names: String) = held.update { it + names }

        fun release(vararg names: String) = held.update { it - names.toSet() }

        fun syncAll(appsListening: suspend () -> Unit = {}): Job = scope.launch { manager.syncAll(appsListening) }

        suspend fun awaitAsked(name: String) = realWait { asked.first { name in it } }

        suspend fun awaitReady(): FirstLoad.Ready = realWait { manager.firstLoad.first { it is FirstLoad.Ready } } as FirstLoad.Ready

        suspend fun awaitWritten(drive: Uuid) = realWait { manager.firstLoad.first { drive in it.written } }

        /** Its part of the first load, however it ended. */
        suspend fun awaitNotAwaited(drive: Uuid) = realWait { manager.firstLoad.first { drive !in awaited(it) } }

        fun awaited(load: FirstLoad = manager.firstLoad.value) = (load as? FirstLoad.Running)?.awaited.orEmpty()

        fun assertRunning(why: String? = null) = assertTrue(manager.firstLoad.value is FirstLoad.Running, why)

        fun assertReady(listWritten: Boolean, why: String? = null) = assertEquals(listWritten, (manager.firstLoad.value as? FirstLoad.Ready)?.listWritten, why)

        fun state(drive: Uuid) = manager.driveStatuses.value.getValue(drive).state
    }

    private fun with(
        vararg mounted: Uuid = arrayOf(contacts, profile, stickers, photos, feed),
        signedOut: Set<Uuid> = emptySet(),
        cursor: Boolean = false,
        syncedOnceOpened: Set<Uuid> = emptySet(),
        started: Boolean = true,
        check: suspend TestScope.(App) -> Unit,
    ) {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            if (cursor) CursorStorage(db, chat).saveCursor(QueryBatchCursor.fromStartPoint(UnixTimeUtc(1_000)))
            val app = App(this, db, mounted.toList(), signedOut, syncedOnceOpened).mount()
            check(if (started) app.start() else app)
        }
        db.close()
    }

    @Test
    fun aSessionWhoseFirstStartFindsTheListsDriveWithoutACursorIsAFirstLoad() = with(started = false) { app ->
        assertEquals(FirstLoad.NotOne, app.manager.firstLoad.value, "nothing says so before the first sync is started")
        assertEquals(setOf(chat, contacts, profile, stickers), app.manager.firstLoadDrives)
        app.start()

        assertEquals(FirstLoad.Running(awaited = setOf(chat, contacts, profile, stickers)), app.manager.firstLoad.value, "before any round runs")
        realWait { app.syncAll().join() }
        app.assertReady(listWritten = true)
    }

    @Test
    fun withACursorItIsNoFirstLoadAndNothingWaits() = with(cursor = true) { app ->
        assertEquals(setOf(chat, contacts, profile, stickers), app.manager.firstLoadDrives, "the same drives in any session")
        app.hold(CONTACTS, PROFILE)
        val round = app.syncAll()

        app.awaitAsked(PHOTOS)
        app.awaitAsked(FEED)
        assertEquals(FirstLoad.NotOne, app.manager.firstLoad.value)

        app.release(CONTACTS, PROFILE)
        realWait { round.join() }
        assertEquals(FirstLoad.NotOne, app.manager.firstLoad.value)
        assertFalse(LIST in app.asked.value)
    }

    @Test
    fun itIsReadyOnceTheListAndTheChatGroupStatusMessagesAreWrittenAndTheOthersHaveEnded() = with { app ->
        app.hold(NEWEST, CONTACTS, PROFILE, STICKERS)
        val round = app.syncAll()

        app.awaitWritten(chat)
        app.awaitAsked(NEWEST)
        assertEquals(listOf(LIST, STATUS_MESSAGES, NEWEST), app.asked.value.filter { it.startsWith("chat") }, "in that order")
        app.assertRunning("the list's drive alone doesn't make it ready")

        for ((name, drive) in listOf(STICKERS to stickers, PROFILE to profile)) {
            app.release(name)
            app.awaitNotAwaited(drive)
            app.assertRunning("after $name")
        }
        assertFalse(PHOTOS in app.asked.value || FEED in app.asked.value, "every other own drive waits for the list")

        app.release(CONTACTS)
        assertTrue(app.awaitReady().listWritten)
        assertTrue(app.state(chat) is DriveState.Synchronizing, "it didn't wait for the newest messages")

        app.awaitAsked(PHOTOS)
        app.awaitAsked(FEED)
        runCurrent()
        assertTrue(round.isActive, "the round still waits for every drive, so sending starts when it did")

        app.release(NEWEST)
        realWait { round.join() }
        app.assertReady(listWritten = true)
        assertNotNull(CursorStorage(app.db, chat).loadCursor())
    }

    @Test
    fun itDoesNotWaitForTheOtherDrives() = with { app ->
        app.hold(NEWEST, PHOTOS, FEED)
        val round = app.syncAll()

        app.awaitReady()
        app.awaitAsked(PHOTOS)
        app.awaitAsked(FEED)
        assertEquals(setOf(chat), app.manager.firstLoad.value.written)

        app.release(NEWEST, PHOTOS, FEED)
        realWait { round.join() }
    }

    @Test
    fun aPartThatIsOverBeforeTheFirstSyncAllCounts() = with { app ->
        app.hold(NEWEST)
        app.manager.syncDrive(chat)
        app.awaitAsked(NEWEST)
        app.awaitWritten(chat)

        val round = app.syncAll()
        assertTrue(app.awaitReady().listWritten, "ready without the round of the list's drive ending")

        app.release(NEWEST)
        realWait { round.join() }
    }

    @Test
    fun aRequestForAHeldDriveWhileItRunsIsDroppedAndItSyncsOnceItIsReady() = with(contacts, profile, stickers, photos, feed, syncedOnceOpened = setOf(vault)) { app ->
        app.hold(LIST, CONTACTS)
        val round = app.syncAll()
        app.awaitAsked(LIST)

        app.manager.syncDrive(photos)
        app.manager.syncDrive(feed)
        app.mountLate(vault)
        app.manager.openDrive(vault)
        // A round trip later, so a request that wasn't dropped has been seen.
        app.release(CONTACTS)
        app.awaitNotAwaited(contacts)
        assertEquals(emptyList(), app.asked.value.filter { it == PHOTOS || it == FEED || it == VAULT }, "an app's own, Chat's own, and one mounted and opened meanwhile")

        app.release(LIST)
        app.awaitReady()
        listOf(PHOTOS, FEED, VAULT).forEach { app.awaitAsked(it) }
        realWait { round.join() }
    }

    @Test
    fun anAppsOwnDriveAmongTheOthersStillWaitsForItsAppToBeHeard() = with { app ->
        val listening = MutableStateFlow(false)
        val round = app.syncAll(appsListening = { listening.first { it } })

        app.awaitAsked(NEWEST)
        app.awaitAsked(STICKERS)
        runCurrent()
        app.assertRunning("Contacts' drives are asked for once Contacts is heard")
        assertFalse(CONTACTS in app.asked.value || PHOTOS in app.asked.value)

        listening.value = true
        app.awaitReady()
        app.awaitAsked(PHOTOS)
        realWait { round.join() }
    }

    @Test
    fun aPeersDriveAndOneThatSyncsOnceItsAppIsOpenedAreAsWithoutAFirstLoad() = with(contacts, profile, photos, peers, syncedOnceOpened = setOf(photos)) { app ->
        app.hold(LIST)
        val round = app.syncAll()
        app.awaitAsked(LIST)

        app.awaitAsked(PEERS)
        app.assertRunning("a peer's drive doesn't wait for the list")

        app.release(LIST)
        app.awaitReady()
        realWait { round.join() }
        assertFalse(PHOTOS in app.asked.value, "ready is not its app being opened")

        app.manager.openDrive(photos)
        app.awaitAsked(PHOTOS)
    }

    @Test
    fun aDriveThatFailsBesideTheListsDoesNotHoldItBack() = with { app ->
        app.failing.value = setOf(CONTACTS, PROFILE, STICKERS)
        val round = app.syncAll()

        assertTrue(app.awaitReady().listWritten)
        realWait { round.join() }
        runCurrent()
        listOf(contacts, profile, stickers).forEach { assertTrue(app.state(it) is DriveState.Failed) }
    }

    @Test
    fun theListOrTheChatGroupStatusMessageCatchUpFailingIsItsRoundEnding() = listOf(LIST, STATUS_MESSAGES).forEach { failing ->
        with { app ->
            app.failing.value = setOf(failing)
            val round = app.syncAll()

            assertFalse(app.awaitReady().listWritten, failing)
            realWait { round.join() }
            runCurrent()
            assertTrue(app.state(chat) is DriveState.Failed, failing)
            assertNull(CursorStorage(app.db, chat).loadCursor(), "so the next sync starts over")
        }
    }

    @Test
    fun theNewestFailingAfterTheListIsWrittenLeavesItReady() = with { app ->
        app.failing.value = setOf(NEWEST)
        val round = app.syncAll()

        assertTrue(app.awaitReady().listWritten)
        realWait { round.join() }
        runCurrent()
        assertTrue(app.state(chat) is DriveState.Failed)
        app.assertReady(listWritten = true)
    }

    @Test
    fun aDriveThatIsNotMountedOrWhoseAppIsNotSignedInIsNotWaitedFor() = with(contacts, profile, photos, signedOut = setOf(contacts, profile)) { app ->
        assertEquals(setOf(chat), app.awaited())
        app.hold(NEWEST)
        val round = app.syncAll()

        assertTrue(app.awaitReady().listWritten, "ready, so the login screen closes")
        assertFalse(CONTACTS in app.asked.value)
        assertTrue(contacts in app.manager.firstLoadDrives && profile in app.manager.firstLoadDrives, "listed all the same")
        listOf(contacts, profile).forEach { assertEquals(DriveState.Initialized, app.state(it), "its row shows as not started") }

        app.release(NEWEST)
        realWait { round.join() }
    }

    @Test
    fun cutOffItIsReadyAndTheNextConnectionStartsOverWithoutTakingThatBack() = listOf(LIST, STATUS_MESSAGES, NEWEST).forEach { cutAt ->
        with { app ->
            app.hold(cutAt, CONTACTS)
            val cut = app.syncAll()
            app.awaitAsked(cutAt)
            app.manager.pause()

            val ready = app.manager.firstLoad.value
            assertTrue(ready is FirstLoad.Ready, "cut off in $cutAt: a paused round has ended, and one that hadn't begun too")
            app.release(cutAt, CONTACTS)
            realWait { cut.join() }
            runCurrent()
            assertNull(CursorStorage(app.db, chat).loadCursor(), "cut off in $cutAt")

            app.asked.value = emptyList()
            app.hold(LIST)
            app.manager.start()
            val again = app.syncAll()
            app.awaitAsked(LIST)
            app.awaitAsked(PHOTOS)
            assertEquals(ready, app.manager.firstLoad.value, "the session stays ready, and no drive waits for the list a second time")

            app.release(LIST)
            realWait { again.join() }
            assertEquals(listOf(LIST, STATUS_MESSAGES, NEWEST), app.asked.value.filter { it.startsWith("chat") }, "started over")
            assertNotNull(CursorStorage(app.db, chat).loadCursor(), "and ended complete")
            assertEquals(ready, app.manager.firstLoad.value)
        }
    }

    @Test
    fun aDriveUnmountedOrSignedOutWhileItIsAwaitedHoldsNothingBack() {
        with { app ->
            app.hold(NEWEST, STICKERS)
            val round = app.syncAll()
            app.awaitAsked(STICKERS)
            app.awaitNotAwaited(contacts)
            app.awaitNotAwaited(profile)
            app.awaitWritten(chat)
            app.assertRunning()

            app.manager.unmountDrive(stickers)
            app.assertReady(listWritten = true)
            app.release(NEWEST, STICKERS)
            realWait { round.join() }
        }
        with { app ->
            app.hold(NEWEST)
            val listening = MutableStateFlow(false)
            val round = app.syncAll(appsListening = { listening.first { it } })
            app.awaitWritten(chat)
            app.awaitNotAwaited(stickers)

            app.signedOutNow.value = setOf(contacts, profile)
            listening.value = true
            assertTrue(app.awaitReady().listWritten, "no round of theirs will start or end")
            app.release(NEWEST)
            realWait { round.join() }
        }
    }

    @Test
    fun afterASignOutTheNextSessionSaysAnew() {
        with { app ->
            realWait { app.syncAll().join() }
            app.assertReady(listWritten = true)

            app.manager.stop()
            assertEquals(FirstLoad.NotOne, app.manager.firstLoad.value)

            app.manager.start()
            realWait { app.syncAll().join() }
            assertEquals(FirstLoad.NotOne, app.manager.firstLoad.value, "this one found a cursor")
        }
        with { app ->
            app.manager.pause()
            app.assertReady(listWritten = false)

            app.manager.stop()
            app.manager.start()
            app.assertRunning("cut off before, this one finds no cursor either")
        }
    }
}
