package id.homebase.api.sync

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.QueryBatchCollectionRequest
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.sync.database.CursorStorage
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.createInMemoryDatabase
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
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

/** [DriveSyncManager.firstLoad]: what makes a session one, what it waits for, and what waits for it. */
class DriveSyncFirstLoadTest {

    private val chat = Uuid.random()
    private val contacts = Uuid.random()
    private val profile = Uuid.random()
    private val stickers = Uuid.random()
    private val photos = Uuid.random()
    private val feed = Uuid.random()
    private val peers = Uuid.random()
    private val names = mapOf(
        chat to CATCH_UP, contacts to CONTACTS, profile to PROFILE, stickers to STICKERS, photos to PHOTOS, feed to FEED, peers to PEERS,
    )

    /** Chat, Contacts and Profile on every device, as in the app; Contacts', Profile's and Photos' drives are their apps'. */
    private inner class App(
        val scope: TestScope,
        val db: DatabaseManager,
        mounted: List<Uuid>,
        signedOut: Set<Uuid> = emptySet(),
        private val syncedOnceOpened: Set<Uuid> = emptySet(),
    ) {
        val asked = MutableStateFlow(emptyList<String>())
        val held = MutableStateFlow(emptySet<String>())
        val failing = MutableStateFlow(emptySet<String>())

        private val engine = MockEngine { request ->
            val path = request.url.encodedPath
            val collection = if (path.endsWith("/query-batch-collection")) request.sent<QueryBatchCollectionRequest>() else null
            val drives = when {
                collection != null -> collection.queries.map { names.getValue(it.driveId) }
                chat.toString() in path -> listOf(request.sent<QueryBatchRequest>().chatRequest())
                else -> listOf(names.entries.single { it.key.toString() in path }.value)
            }
            asked.update { it + drives }
            held.first { now -> drives.none { it in now } }
            when {
                drives.any { it in failing.value } -> respond("", HttpStatusCode.InternalServerError)
                collection != null -> respond("""{"results":[${collection.queries.joinToString(",") { section(it.name) }}]}""", HttpStatusCode.OK)
                else -> respond(EMPTY, HttpStatusCode.OK)
            }
        }

        private fun QueryBatchRequest.chatRequest() = when {
            queryParams.fileType == listOf(8888) -> LIST
            queryParams.dataType == listOf(202) -> STATUS_MESSAGES
            resultOptionsRequest.ordering == QueryBatchSortOrder.NewestFirst -> NEWEST
            else -> CATCH_UP
        }

        private fun section(name: String) =
            """{"name":"$name","invalidDrive":false,"status":"ok","queryTime":0,"includeMetadataHeader":false,"cursorState":null,"searchResults":[],"hasMoreRows":false}"""

        private val credentials = CredentialsManager()
        private val ofApps = setOf(contacts, profile, photos)
        lateinit var manager: DriveSyncManager
        private val toMount = mounted

        suspend fun start(): App {
            credentials.setActiveCredentials(ApiCredentials.create(OdinId("me.test"), "token", SecureByteArray(ByteArray(16))))
            val query = DriveQueryProvider(HttpClient(engine), credentials)
            manager = DriveSyncManager(
                driveQueryProvider = query, credentialsManager = credentials, eventBus = EventBus(), scope = scope.backgroundScope, databaseManager = db,
                mandatoryDrives = (listOf(chat) + toMount.filter { it == contacts || it == profile }).associateWith { names.getValue(it) },
                driveSyncPolicies = mapOf(chat to DriveSyncPolicy(freshStart(8888))),
                appQuery = { if (it in ofApps) query else null },
                appSignedIn = { it !in signedOutNow.value },
                syncedOnceOpened = syncedOnceOpened,
                firstLoadOf = chat,
                firstLoadAlso = setOf(contacts, profile, stickers),
            )
            scope.runCurrent()
            manager.ensureMandatoryMounted()
            toMount.filter { it != contacts && it != profile }.forEach {
                manager.mountDrive(it, names.getValue(it), ownerOdinId = OdinId("peer.test").takeIf { _ -> it == peers })
            }
            manager.start()
            scope.runCurrent()
            return this
        }

        val signedOutNow = MutableStateFlow(signedOut)

        fun hold(vararg names: String) = held.update { it + names }

        fun release(vararg names: String) = held.update { it - names.toSet() }

        fun syncAll(appsListening: suspend () -> Unit = {}): Job = scope.launch { manager.syncAll(appsListening) }

        suspend fun awaitAsked(name: String) = eventually { asked.first { name in it } }

        suspend fun awaitReady(): FirstLoad.Ready = eventually { manager.firstLoad.first { it is FirstLoad.Ready } } as FirstLoad.Ready

        suspend fun awaitPart(drive: Uuid, part: FirstLoadPart) = eventually { manager.driveStatuses.first { it[drive]?.firstLoadPart == part } }

        fun part(drive: Uuid) = manager.driveStatuses.value[drive]?.firstLoadPart

        fun state(drive: Uuid) = manager.driveStatuses.value.getValue(drive).state
    }

    private suspend fun <T> eventually(await: suspend () -> T): T = withContext(Dispatchers.Default) { withTimeout(10.seconds) { await() } }

    private fun with(
        vararg mounted: Uuid = arrayOf(contacts, profile, stickers, photos, feed),
        signedOut: Set<Uuid> = emptySet(),
        cursor: Boolean = false,
        syncedOnceOpened: Set<Uuid> = emptySet(),
        check: suspend TestScope.(App) -> Unit,
    ) {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            if (cursor) CursorStorage(db, chat).saveCursor(QueryBatchCursor.fromStartPoint(UnixTimeUtc(1_000)))
            check(App(this, db, mounted.toList(), signedOut, syncedOnceOpened).start())
        }
        db.close()
    }

    @Test
    fun theDrivesAFirstLoadWaitsForAreMarkedFromTheMountInAnySession() = listOf(false, true).forEach { cursor ->
        with(contacts, profile, stickers, photos, feed, peers, cursor = cursor) { app ->
            fun marked() = app.manager.driveStatuses.value.values.filter { it.inFirstLoad }.map { it.driveId }

            assertEquals(listOf(chat, contacts, profile, stickers), marked(), "before any sync, cursor=$cursor")
            eventually { app.syncAll().join() }
            runCurrent()
            assertEquals(listOf(chat, contacts, profile, stickers), marked(), "cursor=$cursor")
        }
        with(contacts, profile, photos) { app ->
            assertEquals(listOf(chat, contacts, profile), app.manager.driveStatuses.value.values.filter { it.inFirstLoad }.map { it.driveId }, "Stickers isn't mounted")
        }
    }

    @Test
    fun aSessionWhoseFirstSyncFindsTheListsDriveWithoutACursorIsAFirstLoad() = with { app ->
        assertEquals(FirstLoad.NotOne, app.manager.firstLoad.value, "nothing says so before the first sync")
        app.hold(LIST, CONTACTS, PROFILE, STICKERS)
        val round = app.syncAll()
        app.awaitAsked(LIST)

        assertEquals(FirstLoad.Running, app.manager.firstLoad.value)
        listOf(chat, contacts, profile, stickers).forEach { assertEquals(FirstLoadPart.Awaited, app.part(it)) }
        listOf(photos, feed).forEach { assertNull(app.part(it), "not waited for") }

        app.release(LIST, CONTACTS, PROFILE, STICKERS)
        eventually { round.join() }
        assertEquals(FirstLoad.Ready(listWritten = true), app.manager.firstLoad.value)
    }

    @Test
    fun withACursorItIsNoFirstLoadAndNothingWaits() = with(cursor = true) { app ->
        app.hold(CONTACTS, PROFILE)
        val round = app.syncAll()

        app.awaitAsked(PHOTOS)
        app.awaitAsked(FEED)
        assertEquals(FirstLoad.NotOne, app.manager.firstLoad.value)
        assertTrue(app.manager.driveStatuses.value.values.all { it.firstLoadPart == null })

        app.release(CONTACTS, PROFILE)
        eventually { round.join() }
        assertEquals(FirstLoad.NotOne, app.manager.firstLoad.value)
        assertFalse(LIST in app.asked.value)
    }

    @Test
    fun itIsReadyOnceTheListAndTheChatGroupStatusMessagesAreWrittenAndTheOthersHaveEnded() = with { app ->
        app.hold(NEWEST, CONTACTS, PROFILE, STICKERS)
        val round = app.syncAll()

        app.awaitPart(chat, FirstLoadPart.Written)
        app.awaitAsked(NEWEST)
        assertEquals(listOf(LIST, STATUS_MESSAGES, NEWEST), app.asked.value.filter { it.startsWith("chat") }, "in that order")
        assertEquals(FirstLoad.Running, app.manager.firstLoad.value, "the list's drive alone doesn't make it ready")

        for ((name, drive) in listOf(STICKERS to stickers, PROFILE to profile)) {
            app.release(name)
            app.awaitPart(drive, FirstLoadPart.Ended)
            assertEquals(FirstLoad.Running, app.manager.firstLoad.value, "after $name")
        }
        assertFalse(PHOTOS in app.asked.value || FEED in app.asked.value, "every other own drive waits for the list")

        app.release(CONTACTS)
        assertEquals(FirstLoad.Ready(listWritten = true), app.awaitReady())
        assertTrue(app.state(chat) is DriveState.Synchronizing, "it didn't wait for the newest messages")

        app.awaitAsked(PHOTOS)
        app.awaitAsked(FEED)
        runCurrent()
        assertTrue(round.isActive, "the round still waits for every drive, so sending starts when it did")

        app.release(NEWEST)
        eventually { round.join() }
        assertEquals(FirstLoad.Ready(listWritten = true), app.manager.firstLoad.value)
        assertNotNull(CursorStorage(app.db, chat).loadCursor())
    }

    @Test
    fun itDoesNotWaitForTheOtherDrives() = with { app ->
        app.hold(NEWEST, PHOTOS, FEED)
        val round = app.syncAll()

        app.awaitReady()
        app.awaitAsked(PHOTOS)
        app.awaitAsked(FEED)
        assertEquals(FirstLoadPart.Written, app.part(chat))

        app.release(NEWEST, PHOTOS, FEED)
        eventually { round.join() }
    }

    @Test
    fun anAppsOwnDriveAmongTheOthersStillWaitsForItsAppToBeHeard() = with { app ->
        val listening = MutableStateFlow(false)
        val round = app.syncAll(appsListening = { listening.first { it } })

        app.awaitAsked(NEWEST)
        app.awaitAsked(STICKERS)
        runCurrent()
        assertEquals(FirstLoad.Running, app.manager.firstLoad.value, "Contacts' drives are asked for once Contacts is heard")
        assertFalse(CONTACTS in app.asked.value || PHOTOS in app.asked.value)

        listening.value = true
        app.awaitReady()
        app.awaitAsked(PHOTOS)
        eventually { round.join() }
    }

    @Test
    fun aPeersDriveAndOneThatSyncsOnceItsAppIsOpenedAreAsWithoutAFirstLoad() = with(contacts, profile, photos, peers, syncedOnceOpened = setOf(photos)) { app ->
        app.hold(LIST)
        val round = app.syncAll()
        app.awaitAsked(LIST)

        app.awaitAsked(PEERS)
        assertEquals(FirstLoad.Running, app.manager.firstLoad.value, "a peer's drive doesn't wait for the list")

        app.release(LIST)
        app.awaitReady()
        eventually { round.join() }
        assertFalse(PHOTOS in app.asked.value, "ready is not its app being opened")

        app.manager.openDrive(photos)
        app.awaitAsked(PHOTOS)
    }

    @Test
    fun aDriveThatFailsBesideTheListsDoesNotHoldItBack() = with { app ->
        app.failing.value = setOf(CONTACTS, PROFILE, STICKERS)
        val round = app.syncAll()

        assertEquals(FirstLoad.Ready(listWritten = true), app.awaitReady())
        eventually { round.join() }
        runCurrent()
        listOf(contacts, profile, stickers).forEach { assertTrue(app.state(it) is DriveState.Failed) }
    }

    @Test
    fun theListOrTheChatGroupStatusMessageCatchUpFailingIsItsRoundEnding() = listOf(LIST, STATUS_MESSAGES).forEach { failing ->
        with { app ->
            app.failing.value = setOf(failing)
            val round = app.syncAll()

            assertEquals(FirstLoad.Ready(listWritten = false), app.awaitReady(), failing)
            eventually { round.join() }
            runCurrent()
            assertTrue(app.state(chat) is DriveState.Failed, failing)
            assertEquals(FirstLoadPart.Ended, app.part(chat))
            assertNull(CursorStorage(app.db, chat).loadCursor(), "so the next sync starts over")
        }
    }

    @Test
    fun theNewestFailingAfterTheListIsWrittenLeavesItReady() = with { app ->
        app.failing.value = setOf(NEWEST)
        val round = app.syncAll()

        assertEquals(FirstLoad.Ready(listWritten = true), app.awaitReady())
        eventually { round.join() }
        runCurrent()
        assertTrue(app.state(chat) is DriveState.Failed)
        assertEquals(FirstLoad.Ready(listWritten = true), app.manager.firstLoad.value)
    }

    @Test
    fun aDriveThatIsNotMountedOrWhoseAppIsNotSignedInIsNotWaitedFor() = with(contacts, profile, photos, signedOut = setOf(contacts, profile)) { app ->
        app.hold(NEWEST)
        val round = app.syncAll()

        assertEquals(FirstLoad.Ready(listWritten = true), app.awaitReady())
        assertNull(app.part(contacts))
        assertNull(app.part(profile))
        assertFalse(CONTACTS in app.asked.value)

        app.release(NEWEST)
        eventually { round.join() }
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
            eventually { cut.join() }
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
            eventually { again.join() }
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
            app.awaitPart(contacts, FirstLoadPart.Ended)
            app.awaitPart(profile, FirstLoadPart.Ended)
            app.awaitPart(chat, FirstLoadPart.Written)
            assertEquals(FirstLoad.Running, app.manager.firstLoad.value)

            app.manager.unmountDrive(stickers)
            assertTrue(app.manager.firstLoad.value is FirstLoad.Ready)
            app.release(NEWEST, STICKERS)
            eventually { round.join() }
        }
        with { app ->
            app.hold(NEWEST)
            val listening = MutableStateFlow(false)
            val round = app.syncAll(appsListening = { listening.first { it } })
            app.awaitPart(chat, FirstLoadPart.Written)
            app.awaitPart(stickers, FirstLoadPart.Ended)

            app.signedOutNow.value = setOf(contacts, profile)
            listening.value = true
            assertTrue(app.awaitReady().listWritten, "no round of theirs will start or end")
            app.release(NEWEST)
            eventually { round.join() }
        }
    }

    @Test
    fun afterASignOutTheNextSessionSaysAnew() = with { app ->
        eventually { app.syncAll().join() }
        assertTrue(app.manager.firstLoad.value is FirstLoad.Ready)

        app.manager.stop()
        assertEquals(FirstLoad.NotOne, app.manager.firstLoad.value)

        app.manager.start()
        eventually { app.syncAll().join() }
        assertEquals(FirstLoad.NotOne, app.manager.firstLoad.value, "this one found a cursor")
    }

    private companion object {
        const val EMPTY = """{"name":null,"invalidDrive":false,"queryTime":0,"includeMetadataHeader":false,"cursorState":null,"searchResults":[],"hasMoreRows":false}"""
    }
}
