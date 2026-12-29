package id.homebase.api.sync

import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.QueryBatchCollectionRequest
import id.homebase.api.client.drives.QueryBatchRequest
import id.homebase.api.client.drives.QueryBatchResponse
import id.homebase.api.client.drives.QueryBatchSortOrder
import id.homebase.api.client.drives.query.DriveQueryProvider
import id.homebase.api.client.drives.query.QueryBatchCursor
import id.homebase.api.client.eventbus.BackendEvent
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
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/**
 * The syncAll() query-batch-collection wire-up (#1102): one batched page-1 call for the
 * own-host drives, each section routed back into its DriveSync as a prefetched first page,
 * with resumeBatchedRound(null) as the per-drive fallback for every degraded path.
 */
class DriveSyncCollectionTest {

    private val sharedSecret = ByteArray(16)

    private suspend fun buildCredentials(): CredentialsManager {
        val credentialsManager = CredentialsManager()
        credentialsManager.setActiveCredentials(
            ApiCredentials.create(
                domain = OdinId("test.homebase.id"),
                clientAccessToken = "fake-token",
                sharedSecret = SecureByteArray(sharedSecret.copyOf())
            )
        )
        return credentialsManager
    }

    private fun buildManager(
        db: DatabaseManager,
        credentialsManager: CredentialsManager,
        eventBus: EventBus,
        scope: CoroutineScope,
        mockEngine: MockEngine,
        mandatoryDrives: Map<Uuid, String>,
        collectionHead: List<Uuid> = emptyList(),
        collectionTail: List<Uuid> = emptyList(),
        driveSyncPolicies: Map<Uuid, DriveSyncPolicy> = emptyMap(),
        appQuery: (Uuid) -> DriveQueryProvider? = { null },
        appSignedIn: (Uuid) -> Boolean = { true },
    ): DriveSyncManager {
        val driveQueryProvider = DriveQueryProvider(HttpClient(mockEngine), credentialsManager)
        return DriveSyncManager(
            driveQueryProvider = driveQueryProvider,
            credentialsManager = credentialsManager,
            eventBus = eventBus,
            scope = scope,
            databaseManager = db,
            mandatoryDrives = mandatoryDrives,
            driveSyncPolicies = driveSyncPolicies,
            collectionHead = collectionHead,
            collectionTail = collectionTail,
            appQuery = appQuery,
            appSignedIn = appSignedIn,
        )
    }

    private fun isCollectionPath(request: HttpRequestData) =
        request.url.encodedPath == "/api/v2/drives/query-batch-collection"

    private fun sectionJson(
        name: String,
        status: String = "ok",
        invalidDrive: Boolean = false,
        cursorState: String? = null,
        hasMoreRows: Boolean = false,
    ): String {
        val cursor = cursorState?.let {
            "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        } ?: "null"
        return """{"name":"$name","invalidDrive":$invalidDrive,"status":"$status","queryTime":0,""" +
            """"includeMetadataHeader":false,"cursorState":$cursor,"searchResults":[],""" +
            """"hasMoreRows":$hasMoreRows}"""
    }

    private fun collectionBody(vararg sections: String) =
        """{"results":[${sections.joinToString(",")}]}"""

    private fun emptyOkBody(cursorState: String? = null, hasMoreRows: Boolean = false): String {
        val cursor = cursorState?.let {
            "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        } ?: "null"
        return """{"name":null,"invalidDrive":false,"queryTime":0,"includeMetadataHeader":false,""" +
            """"cursorState":$cursor,"searchResults":[],"hasMoreRows":$hasMoreRows}"""
    }

    // ---------------------------------------------------------------------------------------------
    // Manager level
    // ---------------------------------------------------------------------------------------------

    @Test
    fun syncAllIssuesOneCollectionForOwnDrives() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val drives = List(3) { Uuid.random() }
            lateinit var engine: MockEngine
            engine = MockEngine { request ->
                if (isCollectionPath(request)) {
                    val req = request.sent<QueryBatchCollectionRequest>()
                    respond(
                        collectionBody(*req.queries.map { sectionJson(it.name) }.toTypedArray()),
                        HttpStatusCode.OK
                    )
                } else {
                    respond(emptyOkBody(), HttpStatusCode.OK)
                }
            }
            val manager = buildManager(
                db, buildCredentials(), eventBus, backgroundScope, engine,
                mandatoryDrives = drives.associateWith { "Drive $it" },
            )
            val events = mutableListOf<BackendEvent>()
            val collector = launch { eventBus.events.collect { events.add(it) } }

            manager.start()
            runCurrent()
            manager.syncAll()
            runCurrent()

            assertEquals(1, engine.requestHistory.size, "3 own drives must produce exactly 1 request")
            val request = engine.requestHistory.single()
            assertTrue(isCollectionPath(request), "The single request must be the collection call")
            val parsed = request.sent<QueryBatchCollectionRequest>()
            assertEquals(drives.map { it.toString() }.toSet(), parsed.queries.map { it.name }.toSet())
            drives.forEach { driveId ->
                assertTrue(
                    events.any {
                        it is BackendEvent.DriveEvent.Stopped && it.driveId == driveId &&
                            it.result is BackendEvent.DriveResult.Completed
                    },
                    "Drive $driveId should complete from its collection section"
                )
            }
            collector.cancel()
        }
        db.close()
    }

    @Test
    fun budgetExhaustedSectionContinuesPerDrive() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val drives = List(3) { Uuid.random() }
            val starved = drives[2]
            // Seed a real cursor so the starved drive's submitted cursorState is non-trivial.
            val seeded = QueryBatchCursor.fromStartPoint(UnixTimeUtc(111_222L))
            CursorStorage(db, starved).saveCursor(seeded)

            lateinit var engine: MockEngine
            engine = MockEngine { request ->
                if (isCollectionPath(request)) {
                    val req = request.sent<QueryBatchCollectionRequest>()
                    respond(
                        collectionBody(
                            *req.queries.map { section ->
                                if (section.name == starved.toString()) {
                                    // Echo the submitted cursor verbatim, as the server does.
                                    sectionJson(
                                        section.name, status = "budgetExhausted",
                                        cursorState = section.resultOptionsRequest.cursorState,
                                        hasMoreRows = true,
                                    )
                                } else sectionJson(section.name)
                            }.toTypedArray()
                        ),
                        HttpStatusCode.OK
                    )
                } else {
                    respond(emptyOkBody(), HttpStatusCode.OK)
                }
            }
            val manager = buildManager(
                db, buildCredentials(), eventBus, backgroundScope, engine,
                mandatoryDrives = drives.associateWith { "Drive $it" },
            )

            manager.start()
            runCurrent()
            manager.syncAll()
            runCurrent()

            val perDrive = engine.requestHistory.filterNot { isCollectionPath(it) }
            assertEquals(1, perDrive.size, "Only the budget-starved drive continues per-drive")
            assertTrue(
                perDrive.single().url.encodedPath.contains(starved.toString()),
                "The follow-up must target the starved drive"
            )
            assertEquals(
                seeded.toJson(),
                perDrive.single().sent<QueryBatchRequest>().resultOptionsRequest.cursorState,
                "The per-drive continuation must carry the echoed (submitted) cursor"
            )
        }
        db.close()
    }

    @Test
    fun failedSectionFallsBackPerDriveAndKeepsUnmountSemantics() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val drives = List(3) { Uuid.random() }
            val revoked = drives[1]
            lateinit var engine: MockEngine
            engine = MockEngine { request ->
                when {
                    isCollectionPath(request) -> {
                        val req = request.sent<QueryBatchCollectionRequest>()
                        respond(
                            collectionBody(
                                *req.queries.map { section ->
                                    if (section.name == revoked.toString()) {
                                        sectionJson(section.name, status = "noReadGrant", invalidDrive = true)
                                    } else sectionJson(section.name)
                                }.toTypedArray()
                            ),
                            HttpStatusCode.OK
                        )
                    }
                    // The per-drive fallback confirms the revocation through the existing 403 path.
                    request.url.encodedPath.contains(revoked.toString()) ->
                        respond("", HttpStatusCode.Forbidden)
                    else -> respond(emptyOkBody(), HttpStatusCode.OK)
                }
            }
            val manager = buildManager(
                db, buildCredentials(), eventBus, backgroundScope, engine,
                mandatoryDrives = drives.associateWith { "Drive $it" },
            )
            val events = mutableListOf<BackendEvent>()
            val collector = launch { eventBus.events.collect { events.add(it) } }

            manager.start()
            runCurrent()
            manager.syncAll()
            runCurrent()

            assertTrue(
                events.any {
                    it is BackendEvent.DriveEvent.Stopped && it.driveId == revoked &&
                        it.result is BackendEvent.DriveResult.PermissionDenied
                },
                "The revoked drive must go through the existing 403 → PermissionDenied path"
            )
            // The eventBus collector unmounts on PermissionDenied — same as a per-drive 403 today.
            runCurrent()
            assertFalse(
                manager.driveStatuses.value.containsKey(revoked),
                "PermissionDenied must unmount the drive for the session"
            )
            // The healthy drives completed from their sections, no per-drive calls for them.
            val perDrive = engine.requestHistory.filterNot { isCollectionPath(it) }
            assertEquals(1, perDrive.size, "Only the failed section falls back per-drive")
            collector.cancel()
        }
        db.close()
    }

    @Test
    fun collectionHttpFailureFallsBackPerDrive() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val drives = List(3) { Uuid.random() }
            lateinit var engine: MockEngine
            engine = MockEngine { request ->
                if (isCollectionPath(request)) {
                    respond("boom", HttpStatusCode.InternalServerError)
                } else {
                    respond(emptyOkBody(), HttpStatusCode.OK)
                }
            }
            val manager = buildManager(
                db, buildCredentials(), eventBus, backgroundScope, engine,
                mandatoryDrives = drives.associateWith { "Drive $it" },
            )
            val events = mutableListOf<BackendEvent>()
            val collector = launch { eventBus.events.collect { events.add(it) } }

            manager.start()
            runCurrent()
            manager.syncAll()
            runCurrent()

            val perDrive = engine.requestHistory.filterNot { isCollectionPath(it) }
            assertEquals(3, perDrive.size, "Every drive must fall back to its own per-drive round")
            drives.forEach { driveId ->
                assertEquals(
                    1,
                    events.count { it is BackendEvent.DriveEvent.Started && it.driveId == driveId },
                    "Exactly one round per drive despite the failed collection"
                )
                assertTrue(
                    events.any {
                        it is BackendEvent.DriveEvent.Stopped && it.driveId == driveId &&
                            it.result is BackendEvent.DriveResult.Completed
                    },
                    "Drive $driveId must complete via the fallback"
                )
            }
            collector.cancel()
        }
        db.close()
    }

    @Test
    fun missingSectionFallsBackPerDrive() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val drives = List(3) { Uuid.random() }
            val dropped = drives[0]
            lateinit var engine: MockEngine
            engine = MockEngine { request ->
                if (isCollectionPath(request)) {
                    val req = request.sent<QueryBatchCollectionRequest>()
                    respond(
                        collectionBody(
                            *req.queries.filter { it.name != dropped.toString() }
                                .map { sectionJson(it.name) }.toTypedArray()
                        ),
                        HttpStatusCode.OK
                    )
                } else {
                    respond(emptyOkBody(), HttpStatusCode.OK)
                }
            }
            val manager = buildManager(
                db, buildCredentials(), eventBus, backgroundScope, engine,
                mandatoryDrives = drives.associateWith { "Drive $it" },
            )
            val events = mutableListOf<BackendEvent>()
            val collector = launch { eventBus.events.collect { events.add(it) } }

            manager.start()
            runCurrent()
            manager.syncAll()
            runCurrent()

            val perDrive = engine.requestHistory.filterNot { isCollectionPath(it) }
            assertEquals(1, perDrive.size, "A dropped section must NOT read as 'no changes' — it re-queries per-drive")
            assertTrue(perDrive.single().url.encodedPath.contains(dropped.toString()))
            drives.forEach { driveId ->
                assertTrue(
                    events.any {
                        it is BackendEvent.DriveEvent.Stopped && it.driveId == driveId &&
                            it.result is BackendEvent.DriveResult.Completed
                    },
                    "Drive $driveId must still complete"
                )
            }
            collector.cancel()
        }
        db.close()
    }

    @Test
    fun remoteDriveExcludedFromCollection() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val ownDrives = List(2) { Uuid.random() }
            val remoteDrive = Uuid.random()
            lateinit var engine: MockEngine
            engine = MockEngine { request ->
                if (isCollectionPath(request)) {
                    val req = request.sent<QueryBatchCollectionRequest>()
                    respond(
                        collectionBody(*req.queries.map { sectionJson(it.name) }.toTypedArray()),
                        HttpStatusCode.OK
                    )
                } else {
                    respond(emptyOkBody(), HttpStatusCode.OK)
                }
            }
            val manager = buildManager(
                db, buildCredentials(), eventBus, backgroundScope, engine,
                mandatoryDrives = ownDrives.associateWith { "Own $it" },
            )
            // Mount the peer drive before start() so it isn't kicked at mount time.
            manager.mountDrive(remoteDrive, "Community", ownerOdinId = OdinId("peer.example.com"))
            val remoteStopped = async(start = CoroutineStart.UNDISPATCHED) {
                eventBus.events.first { it is BackendEvent.DriveEvent.Stopped && it.driveId == remoteDrive }
            }
            manager.start()
            runCurrent()
            manager.syncAll()
            runCurrent()
            // syncAll kicks a remote drive without waiting for it, and its request leaves the test scheduler.
            withContext(Dispatchers.Default) { withTimeout(10.seconds) { remoteStopped.await() } }

            val collection = engine.requestHistory.single { isCollectionPath(it) }
            val parsed = collection.sent<QueryBatchCollectionRequest>()
            assertFalse(
                parsed.queries.any { it.name == remoteDrive.toString() },
                "A peer-hosted drive must not be a section of the own-host collection"
            )
            val peerRequests = engine.requestHistory.filter { it.url.encodedPath.startsWith("/api/v2/peer/") }
            assertEquals(1, peerRequests.size, "The remote drive must still sync over the peer path")
            assertTrue(peerRequests.single().url.encodedPath.contains(remoteDrive.toString()))
        }
        db.close()
    }

    // As Location's drive once Location is signed in: its own sign-in, not a section of Chat's collection.
    @Test
    fun aDriveOfASignedInAppSyncsOnItsOwnQueryApartFromTheCollection() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val ownDrives = List(2) { Uuid.random() }
            val appDrive = Uuid.random()
            val engine = MockEngine { request ->
                if (isCollectionPath(request)) {
                    val req = request.sent<QueryBatchCollectionRequest>()
                    respond(collectionBody(*req.queries.map { sectionJson(it.name) }.toTypedArray()), HttpStatusCode.OK)
                } else {
                    respond(emptyOkBody(), HttpStatusCode.OK)
                }
            }
            val appEngine = MockEngine { respond(emptyOkBody(), HttpStatusCode.OK) }
            val appQuery = DriveQueryProvider(HttpClient(appEngine), buildCredentials())
            val manager = buildManager(
                db, buildCredentials(), EventBus(), backgroundScope, engine,
                mandatoryDrives = (ownDrives + appDrive).associateWith { "Drive $it" },
                appQuery = { if (it == appDrive) appQuery else null },
            )
            manager.start()
            runCurrent()
            // syncAll waits for the app's drive, as for the collection.
            manager.syncAll()

            val parsed = engine.requestHistory.single { isCollectionPath(it) }.sent<QueryBatchCollectionRequest>()
            assertFalse(parsed.queries.any { it.name == appDrive.toString() }, "the app's drive isn't a section of Chat's collection")
            assertTrue(engine.requestHistory.none { it.url.encodedPath.contains(appDrive.toString()) }, "nor queried on Chat's sign-in")
            assertTrue(appEngine.requestHistory.isNotEmpty(), "it syncs on its own app's sign-in")
        }
        db.close()
    }

    // Listen first: the catch-up of an app's drive comes after the live connection hears the app.
    @Test
    fun aDriveOfAnAppIsAskedForOnceItsAppIsListening() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val ownDrives = List(2) { Uuid.random() }
            val appDrive = Uuid.random()
            val engine = MockEngine { request ->
                if (isCollectionPath(request)) {
                    val req = request.sent<QueryBatchCollectionRequest>()
                    respond(collectionBody(*req.queries.map { sectionJson(it.name) }.toTypedArray()), HttpStatusCode.OK)
                } else {
                    respond(emptyOkBody(), HttpStatusCode.OK)
                }
            }
            val appEngine = MockEngine { respond(emptyOkBody(), HttpStatusCode.OK) }
            val appQuery = DriveQueryProvider(HttpClient(appEngine), buildCredentials())
            val manager = buildManager(
                db, buildCredentials(), EventBus(), backgroundScope, engine,
                mandatoryDrives = (ownDrives + appDrive).associateWith { "Drive $it" },
                appQuery = { if (it == appDrive) appQuery else null },
            )
            manager.start()
            runCurrent()
            val listening = CompletableDeferred<Unit>()
            val asked = mutableListOf<Uuid>()
            val round = launch {
                manager.syncAll(listening = { drive ->
                    asked += drive
                    listening.await()
                })
            }
            withContext(Dispatchers.Default) { withTimeout(10.seconds) { while (engine.requestHistory.none { isCollectionPath(it) }) delay(10) } }
            runCurrent()

            assertEquals(listOf(appDrive), asked, "only an app's own drive waits")
            assertTrue(appEngine.requestHistory.isEmpty(), "not asked for before its app is listening")
            assertTrue(round.isActive, "and the round waits for it, as before")

            listening.complete(Unit)
            withContext(Dispatchers.Default) { withTimeout(10.seconds) { round.join() } }
            assertTrue(appEngine.requestHistory.isNotEmpty())
        }
        db.close()
    }

    // An app missing has no drives: while it's signed out, its drive waits, on neither sign-in.
    @Test
    fun aDriveOfASignedOutAppWaits() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val ownDrives = List(2) { Uuid.random() }
            val appDrive = Uuid.random()
            val engine = MockEngine { request ->
                if (isCollectionPath(request)) {
                    val req = request.sent<QueryBatchCollectionRequest>()
                    respond(collectionBody(*req.queries.map { sectionJson(it.name) }.toTypedArray()), HttpStatusCode.OK)
                } else {
                    respond(emptyOkBody(), HttpStatusCode.OK)
                }
            }
            val appEngine = MockEngine { respond(emptyOkBody(), HttpStatusCode.OK) }
            val appQuery = DriveQueryProvider(HttpClient(appEngine), buildCredentials())
            val manager = buildManager(
                db, buildCredentials(), EventBus(), backgroundScope, engine,
                mandatoryDrives = (ownDrives + appDrive).associateWith { "Drive $it" },
                appQuery = { if (it == appDrive) appQuery else null },
                appSignedIn = { it != appDrive },
            )
            manager.start()
            runCurrent()
            manager.syncAll()
            runCurrent()

            assertTrue(appEngine.requestHistory.isEmpty())
            assertTrue(engine.requestHistory.none { it.url.encodedPath.contains(appDrive.toString()) })
            assertFalse(engine.requestHistory.single { isCollectionPath(it) }.sent<QueryBatchCollectionRequest>().queries.any { it.name == appDrive.toString() })
        }
        db.close()
    }

    @Test
    fun singleEligibleDriveSkipsCollection() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val driveId = Uuid.random()
            lateinit var engine: MockEngine
            engine = MockEngine { respond(emptyOkBody(), HttpStatusCode.OK) }
            val manager = buildManager(
                db, buildCredentials(), eventBus, backgroundScope, engine,
                mandatoryDrives = mapOf(driveId to "Only Drive"),
            )

            manager.start()
            runCurrent()
            manager.syncAll()
            runCurrent()

            assertEquals(1, engine.requestHistory.size)
            assertFalse(
                isCollectionPath(engine.requestHistory.single()),
                "A collection of one is a query-batch with extra wrapping — go straight per-drive"
            )
        }
        db.close()
    }

    @Test
    fun busyDriveGetsKillroyNotSection() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val drives = List(3) { Uuid.random() }
            val busy = drives[2]
            lateinit var engine: MockEngine
            engine = MockEngine { request ->
                when {
                    isCollectionPath(request) -> {
                        val req = request.sent<QueryBatchCollectionRequest>()
                        respond(
                            collectionBody(*req.queries.map { sectionJson(it.name) }.toTypedArray()),
                            HttpStatusCode.OK
                        )
                    }
                    // The busy drive's in-flight per-drive round never returns.
                    request.url.encodedPath.contains(busy.toString()) -> awaitCancellation()
                    else -> respond(emptyOkBody(), HttpStatusCode.OK)
                }
            }
            val manager = buildManager(
                db, buildCredentials(), eventBus, backgroundScope, engine,
                mandatoryDrives = drives.associateWith { "Drive $it" },
            )

            manager.start()
            runCurrent()
            manager.syncDrive(busy) // takes the busy drive's sync lock, hangs on HTTP
            runCurrent()
            manager.syncAll()
            runCurrent()

            val collection = engine.requestHistory.single { isCollectionPath(it) }
            val parsed = collection.sent<QueryBatchCollectionRequest>()
            assertEquals(2, parsed.queries.size, "The locked drive must not be a section")
            assertFalse(parsed.queries.any { it.name == busy.toString() })
        }
        db.close()
    }

    @Test
    fun collectionHeadFirstAndTailLast() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val chatLike = Uuid.random()
            val feedLike = Uuid.random()
            val small = List(2) { Uuid.random() }
            // Head and tail are mounted away from their final positions so the ordering is proven.
            val mounts = linkedMapOf(
                feedLike to "Feed",
                small[0] to "Contacts", small[1] to "Profile",
                chatLike to "Chat",
            )
            lateinit var engine: MockEngine
            engine = MockEngine { request ->
                if (isCollectionPath(request)) {
                    val req = request.sent<QueryBatchCollectionRequest>()
                    respond(
                        collectionBody(*req.queries.map { sectionJson(it.name) }.toTypedArray()),
                        HttpStatusCode.OK
                    )
                } else respond(emptyOkBody(), HttpStatusCode.OK)
            }
            val manager = buildManager(
                db, buildCredentials(), eventBus, backgroundScope, engine,
                mandatoryDrives = mounts,
                collectionHead = listOf(chatLike),
                collectionTail = listOf(feedLike),
            )

            manager.start()
            runCurrent()
            manager.syncAll()
            runCurrent()

            val parsed = engine.requestHistory.single { isCollectionPath(it) }.sent<QueryBatchCollectionRequest>()
            val names = parsed.queries.map { it.name }
            assertEquals(
                listOf(chatLike.toString(), small[0].toString(), small[1].toString(), feedLike.toString()),
                names,
                "Head drive first, then small drives (mount order), then the tail"
            )
        }
        db.close()
    }

    @Test
    fun aDriveWithAFreshStartOfItsOwnIsLeftOutOfTheCollection() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val plain = List(2) { Uuid.random() }
            val windowed = Uuid.random()
            lateinit var engine: MockEngine
            engine = MockEngine { request ->
                if (isCollectionPath(request)) {
                    val req = request.sent<QueryBatchCollectionRequest>()
                    respond(
                        collectionBody(*req.queries.map { sectionJson(it.name) }.toTypedArray()),
                        HttpStatusCode.OK
                    )
                } else {
                    respond(emptyOkBody(), HttpStatusCode.OK)
                }
            }
            val manager = buildManager(
                db, buildCredentials(), eventBus, backgroundScope, engine,
                mandatoryDrives = (plain + windowed).associateWith { "Drive $it" },
                driveSyncPolicies = mapOf(
                    windowed to DriveSyncPolicy(freshStart(8888))
                ),
            )

            manager.start()
            runCurrent()
            manager.syncAll()
            runCurrent()

            val collection = engine.requestHistory.single { isCollectionPath(it) }
            assertEquals(
                plain.map { it.toString() }.toSet(),
                collection.sent<QueryBatchCollectionRequest>().queries.map { it.name }.toSet(),
                "A drive with a fresh start of its own must not be a collection section"
            )

            val perDrive = engine.requestHistory.filterNot { isCollectionPath(it) }
            assertEquals(2, perDrive.size, "Policy drive: its first files, then the newest")
            perDrive.forEach {
                assertTrue(it.url.encodedPath.contains(windowed.toString()))
            }
            val initialQuery = perDrive[0].sent<QueryBatchRequest>()
            assertEquals(listOf(8888), initialQuery.queryParams.fileType)
            assertEquals(null, initialQuery.resultOptionsRequest.cursorState)
            val newest = perDrive[1].sent<QueryBatchRequest>()
            assertEquals(null, newest.queryParams.fileType)
            assertEquals(QueryBatchSortOrder.NewestFirst, newest.resultOptionsRequest.ordering)
        }
        db.close()
    }

    /** A reconnect is what syncs a failed drive again: it starts over then, and nothing asks in between. */
    @Test
    fun aFreshStartThatFailedStartsOverAtTheNextSyncOfFailedDrives() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val drive = Uuid.random()
            val eventBus = EventBus()
            var offline = true
            val asked = mutableListOf<List<Int>?>()
            val engine = MockEngine { request ->
                asked += request.sent<QueryBatchRequest>().queryParams.fileType
                if (offline) throw kotlinx.io.IOException("offline") else respond(emptyOkBody(), HttpStatusCode.OK)
            }
            val manager = buildManager(
                db, buildCredentials(), eventBus, backgroundScope, engine,
                mandatoryDrives = mapOf(drive to "Chat"), driveSyncPolicies = mapOf(drive to DriveSyncPolicy(freshStart(8888))),
            )
            runCurrent()
            manager.start()
            manager.syncAll()
            advanceTimeBy(1.hours)
            runCurrent()
            assertEquals<List<List<Int>?>>(listOf(listOf(8888)), asked)
            assertTrue(manager.driveStatuses.value.getValue(drive).state is DriveState.Failed)

            offline = false
            manager.syncAllFailed()
            runCurrent()

            assertEquals(listOf(listOf(8888), listOf(8888), null), asked)
            assertTrue(manager.driveStatuses.value.getValue(drive).state is DriveState.Completed)
        }
        db.close()
    }

    @Test
    fun policyExclusionBelowTwoSectionsSkipsCollectionEntirely() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val plain = Uuid.random()
            val windowed = Uuid.random()
            lateinit var engine: MockEngine
            engine = MockEngine { respond(emptyOkBody(), HttpStatusCode.OK) }
            val manager = buildManager(
                db, buildCredentials(), eventBus, backgroundScope, engine,
                mandatoryDrives = mapOf(plain to "Plain", windowed to "Windowed"),
                driveSyncPolicies = mapOf(
                    windowed to DriveSyncPolicy(freshStart(8888))
                ),
            )
            val events = mutableListOf<BackendEvent>()
            val collector = launch { eventBus.events.collect { events.add(it) } }

            manager.start()
            runCurrent()
            manager.syncAll()
            runCurrent()

            assertFalse(
                engine.requestHistory.any { isCollectionPath(it) },
                "One eligible section left is not a collection"
            )
            listOf(plain, windowed).forEach { driveId ->
                assertTrue(
                    events.any {
                        it is BackendEvent.DriveEvent.Stopped && it.driveId == driveId &&
                            it.result is BackendEvent.DriveResult.Completed
                    },
                    "Drive $driveId must complete via its per-drive round"
                )
            }
            collector.cancel()
        }
        db.close()
    }

    @Test
    fun policyDriveWithExistingCursorJoinsCollection() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val plain = List(2) { Uuid.random() }
            val windowed = Uuid.random()
            val seeded = QueryBatchCursor.fromStartPoint(UnixTimeUtc(333_444L))
            CursorStorage(db, windowed).saveCursor(seeded)

            lateinit var engine: MockEngine
            engine = MockEngine { request ->
                if (isCollectionPath(request)) {
                    val req = request.sent<QueryBatchCollectionRequest>()
                    respond(
                        collectionBody(*req.queries.map { sectionJson(it.name) }.toTypedArray()),
                        HttpStatusCode.OK
                    )
                } else {
                    respond(emptyOkBody(), HttpStatusCode.OK)
                }
            }
            val manager = buildManager(
                db, buildCredentials(), eventBus, backgroundScope, engine,
                mandatoryDrives = (plain + windowed).associateWith { "Drive $it" },
                driveSyncPolicies = mapOf(
                    windowed to DriveSyncPolicy(freshStart(8888))
                ),
            )

            manager.start()
            runCurrent()
            manager.syncAll()
            runCurrent()

            val request = engine.requestHistory.single()
            assertTrue(isCollectionPath(request), "An incremental policy drive is prefetchable — one collection call only")
            val parsed = request.sent<QueryBatchCollectionRequest>()
            assertEquals(3, parsed.queries.size)
            assertEquals(
                seeded.toJson(),
                parsed.queries.single { it.name == windowed.toString() }
                    .resultOptionsRequest.cursorState,
                "The policy drive's section must carry its persisted cursor"
            )
        }
        db.close()
    }

    // ---------------------------------------------------------------------------------------------
    // DriveSync level
    // ---------------------------------------------------------------------------------------------

    private suspend fun buildSync(
        db: DatabaseManager,
        mockEngine: MockEngine,
        eventBus: EventBus,
        scope: CoroutineScope,
        driveId: Uuid,
    ): DriveSync {
        val credentialsManager = buildCredentials()
        val driveQueryProvider = DriveQueryProvider(HttpClient(mockEngine), credentialsManager)
        return DriveSync(
            identityId = credentialsManager.requireActiveCredentials().getIdentityId(),
            driveId = driveId,
            driveQueryProvider = { driveQueryProvider },
            databaseManager = db,
            eventBus = eventBus,
            scope = scope,
        )
    }

    @Test
    fun prefetchedPageConsumedWithoutHttpAndAdvancesCursor() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val driveId = Uuid.random()
            val engine = MockEngine { respond(emptyOkBody(), HttpStatusCode.OK) }
            val sync = buildSync(db, engine, eventBus, backgroundScope, driveId)
            val prefetchCursor = QueryBatchCursor.fromStartPoint(UnixTimeUtc(42_000L)).toJson()

            val round = sync.beginBatchedRound()
            assertNotNull(round, "Idle drive must hand out a batched round")
            assertNotNull(round.request, "Default policy must be prefetchable")
            sync.resumeBatchedRound(
                round,
                QueryBatchResponse(cursorState = prefetchCursor, hasMoreRows = false)
            ).join()
            runCurrent()

            assertEquals(0, engine.requestHistory.size, "A done prefetched page must cost zero HTTP calls")

            // The next round proves the in-memory cursor advanced to the prefetched cursorState.
            sync.sync()?.join()
            runCurrent()
            assertEquals(1, engine.requestHistory.size)
            assertEquals(
                prefetchCursor,
                engine.requestHistory.single().sent<QueryBatchRequest>().resultOptionsRequest.cursorState,
            )
        }
        db.close()
    }

    @Test
    fun prefetchedPageWithMoreRowsPaginatesPerDrive() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val driveId = Uuid.random()
            val engine = MockEngine { respond(emptyOkBody(), HttpStatusCode.OK) }
            val sync = buildSync(db, engine, eventBus, backgroundScope, driveId)
            val echoedCursor = QueryBatchCursor.fromStartPoint(UnixTimeUtc(77_000L)).toJson()

            val round = sync.beginBatchedRound()!!
            sync.resumeBatchedRound(
                round,
                // What a budgetExhausted section looks like after toQueryBatchResponse():
                // no rows, the submitted cursor echoed, more rows advertised.
                QueryBatchResponse(cursorState = echoedCursor, hasMoreRows = true)
            ).join()
            runCurrent()

            assertEquals(1, engine.requestHistory.size, "hasMoreRows must continue per-drive")
            assertEquals(
                echoedCursor,
                engine.requestHistory.single().sent<QueryBatchRequest>().resultOptionsRequest.cursorState,
                "Page 2 must resume from the prefetched page's cursor"
            )
        }
        db.close()
    }

    @Test
    fun killroySetDuringBatchedRoundTriggersResync() {
        val db = DatabaseManager({ createInMemoryDatabase() })
        runTest {
            val eventBus = EventBus()
            val driveId = Uuid.random()
            val engine = MockEngine { respond(emptyOkBody(), HttpStatusCode.OK) }
            val sync = buildSync(db, engine, eventBus, backgroundScope, driveId)

            val events = mutableListOf<BackendEvent>()
            val collector = launch { eventBus.events.collect { events.add(it) } }
            runCurrent() // subscribe the collector before begin emits Started

            val round = sync.beginBatchedRound()!!
            // A WS change lands mid-collection: sync() finds the lock held and flags killroy.
            assertEquals(null, sync.sync(), "sync() during a batched round must coalesce, not run")
            sync.resumeBatchedRound(
                round,
                QueryBatchResponse(cursorState = null, hasMoreRows = false)
            ).join()
            // The killroy re-sync is a NEW job launched from the batched round's tail. Its HTTP
            // hops to a real dispatcher, so assert on the Started event it emits on the test
            // scheduler at performSync entry — the deterministic proof a follow-up round ran.
            advanceUntilIdle()

            assertEquals(
                2,
                events.count { it is BackendEvent.DriveEvent.Started && it.driveId == driveId },
                "The change signalled during the collection round trip must trigger a follow-up round"
            )
            collector.cancel()
        }
        db.close()
    }
}
