package id.homebase.core.contacts

import id.homebase.api.client.BlockingCircle
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.connections.CircleWithMembers
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.connections.CreateAppCircleRequest
import id.homebase.api.client.connections.RedactedCircleDefinition
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.AppNotSignedIn
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import id.homebase.api.youauth.HomebaseApp
import id.homebase.core.files.InMemoryFileOps
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OdinDatabase
import id.homebase.core.config.AppConfig
import id.homebase.core.config.CONTACTS_APP
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import id.homebase.api.client.eventbus.BackendEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid

class ConnectionServiceCircleCacheTest {

    private val circleId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    private val sam = OdinId("sam.homebase.id")
    private val kim = OdinId("kim.homebase.id")

    private fun circle(vararg members: OdinId) = CircleWithMembers(
        circle = RedactedCircleDefinition(id = circleId, name = "Locate"),
        members = members.toList(),
    )

    @Test
    fun offlineColdStartShowsCachedCirclesAsLoaded() = withHarness { h ->
        h.cache.persistCircles(listOf(circle(sam)))

        val service = h.service(online = null)
        service.start()
        val state = withTimeout(10_000) { service.circles.first { it.isLoaded } }

        assertEquals(setOf("sam.homebase.id"), state.membersOf(circleId))
    }

    @Test
    fun coldStartWithNoCacheStaysNotLoaded() = withHarness { h ->
        val service = h.service(online = null)
        service.start()
        service.refresh()

        assertFalse(service.circles.value.isLoaded)
    }

    @Test
    fun successfulFetchOverwritesCacheAndNextColdStartSeesIt() = withHarness { h ->
        h.cache.persistCircles(listOf(circle(sam)))

        h.service(online = """[{"circle":{"id":"$circleId","name":"Locate"},"members":["kim.homebase.id"]}]""")
            .refresh()

        val coldStart = h.service(online = null)
        coldStart.start()
        val state = withTimeout(10_000) { coldStart.circles.first { it.isLoaded } }
        assertEquals(setOf(kim.domainName), state.membersOf(circleId))
    }

    @Test
    fun emptySuccessfulFetchReplacesCachedCircles() = withHarness { h ->
        h.cache.persistCircles(listOf(circle(sam)))

        h.service(online = "[]").refresh()

        assertEquals(emptyList(), h.cache.hydrateCircles())
        val coldStart = h.service(online = null)
        coldStart.start()
        val state = withTimeout(10_000) { coldStart.circles.first { it.isLoaded } }
        assertTrue(state.circles.isEmpty())
    }

    @Test
    fun logoutWipeClearsCircleCache() = withHarness { h ->
        h.cache.persistCircles(listOf(circle(sam)))

        h.dbm.wipeAndRecreate()

        assertNull(h.cache.hydrateCircles())
    }

    @Test
    fun aCircleChangesOnItsOwningAppsSignInAndANewCircleOrAReviewOrItsClearingOnContacts() = withHarness { h ->
        val contactsCircle = Uuid.random()
        val emergencyCircle = Uuid.random()
        val momentsCircle = Uuid.random()
        val location = Uuid.random()
        val onChat = mutableListOf<String>()
        val onContacts = mutableListOf<String>()
        val onLocation = mutableListOf<String>()
        val service = h.service(
            online = """[
                {"circle":{"id":"${contactsCircle.toHexString()}","name":"Friends","appId":"${CONTACTS_APP.id}"},"members":[]},
                {"circle":{"id":"${emergencyCircle.toHexString()}","name":"Emergency","appId":"$location"},"members":[]},
                {"circle":{"id":"${momentsCircle.toHexString()}","name":"Moments","appId":"${Uuid.random()}"},"members":[]}
            ]""",
            onChat = onChat,
            onContacts = onContacts,
            apps = mapOf(location to onLocation),
        )

        runCatching { service.addToCircle(contactsCircle, sam) }
        runCatching { service.removeFromCircle(contactsCircle, sam) }
        runCatching { service.addToCircle(emergencyCircle, sam) }
        runCatching { service.removeFromCircle(emergencyCircle, sam) }
        runCatching { service.addToCircle(momentsCircle, sam) }
        runCatching { service.removeFromCircle(momentsCircle, sam) }
        runCatching { service.createCircle(CreateAppCircleRequest(name = "Book club", slug = "book-club")) }
        runCatching { service.reviewConnection(sam, listOf(contactsCircle, momentsCircle)) }
        runCatching { service.clearConnectionReview(sam) }

        assertEquals(listOf("/circles/add", "/circles/revoke", "/circles/create", "/review", "/review/clear"), onContacts)
        assertEquals(listOf("/circles/add", "/circles/revoke"), onLocation)
        assertEquals(listOf("/circles/add", "/circles/revoke"), onChat)
    }

    @Test
    fun whileItsAppIsntSignedInACircleGivesNothingButStillTakesAwayOnChats() = withHarness { h ->
        val contactsCircle = Uuid.random()
        val onChat = mutableListOf<String>()
        val onContacts = mutableListOf<String>()
        val service = h.service(
            online = """[{"circle":{"id":"${contactsCircle.toHexString()}","name":"Friends","appId":"${CONTACTS_APP.id}"},"members":[]}]""",
            onChat = onChat,
            onContacts = onContacts,
            contactsSignedIn = false,
        )

        assertFailsWith<AppNotSignedIn> { service.addToCircle(contactsCircle, sam) }
        assertFailsWith<AppNotSignedIn> { service.setCircleEnabled(contactsCircle, true) }
        service.removeFromCircle(contactsCircle, sam)
        service.setCircleEnabled(contactsCircle, false)

        assertEquals(listOf("/circles/revoke", "/circles/disable"), onChat)
        assertTrue(onContacts.isEmpty())
    }

    @Test
    fun anUnreviewLeavingCirclesTakesThemOutThenClearsOnContacts_andAFailedRemovalStopsTheRestButStillAsksToClear() = withHarness { h ->
        val vault = Uuid.random()
        val feed = Uuid.random()
        val blocking = listOf(BlockingCircle(vault.toString(), "Vault"), BlockingCircle(feed.toString(), "Feed"))
        val circles = """[
            {"circle":{"id":"${vault.toHexString()}","name":"Vault","appId":"${Uuid.random()}"},"members":[]},
            {"circle":{"id":"${feed.toHexString()}","name":"Feed","appId":"${Uuid.random()}"},"members":[]}
        ]"""
        for ((refused, revokes) in listOf(emptySet<String>() to 2, setOf("/circles/revoke") to 1)) {
            val onChat = mutableListOf<String>()
            val onContacts = mutableListOf<String>()
            h.service(circles, onChat, onContacts, refused = refused).clearReviewLeavingCircles(sam, blocking)

            assertEquals(List(revokes) { "/circles/revoke" }, onChat, "refused: $refused")
            assertEquals(listOf("/review/clear"), onContacts, "refused: $refused")
        }

        val onChat = mutableListOf<String>()
        assertFailsWith<AppNotSignedIn> {
            h.service(circles, onChat, contactsSignedIn = false).clearReviewLeavingCircles(sam, blocking)
        }
        assertTrue(onChat.isEmpty(), "nothing taken away while the review can't then be cleared")
    }

    @Test
    fun enrolmentCandidatesAreAskedOnContactsSignInAndNotAtAllWithoutIt() = withHarness { h ->
        val onChat = mutableListOf<String>()
        val onContacts = mutableListOf<String>()
        runCatching { h.service("[]", onChat, onContacts).getContactsEnrollmentCandidates() }
        assertEquals(listOf("/circles/enrollment-candidates"), onContacts)

        assertEquals(emptyList(), h.service("[]", onChat, contactsSignedIn = false).getContactsEnrollmentCandidates())
        assertTrue(onChat.isEmpty())
    }

    @Test
    fun contactsCirclesChangeHereOnlyOnceContactsIsSignedIn() = withHarness { h ->
        fun owned(appId: String) = RedactedCircleDefinition(id = "aa", name = "c", appId = Uuid.parse(appId))
        val chat = AppConfig.APP.id.toString()
        val contacts = CONTACTS_APP.id.toString()
        val other = "11111111-2222-4333-8444-555555555555"
        val signedIn = h.service(null)
        assertEquals(listOf(true, true, false), listOf(chat, contacts, other).map { signedIn.changesHere(owned(it)) })
        val notYet = h.service(null, contactsSignedIn = false)
        assertEquals(listOf(true, false, false), listOf(chat, contacts, other).map { notYet.changesHere(owned(it)) })
    }

    @Test
    fun anEventWaitsForAConnectMadeHereAndIsSkippedOnlyOnceItSucceeded() = withHarness { h ->
        val service = h.service(online = "[]")
        suspend fun askedDuring(made: Boolean, connect: suspend () -> Unit): Boolean = coroutineScope {
            val gate = CompletableDeferred<Unit>()
            val connecting = launch {
                runCatching { service.connectingHere(sam, made = { made }) { gate.await(); connect() } }
            }
            val asked = async(start = CoroutineStart.UNDISPATCHED) {
                yield()
                service.wasMadeHere(sam)
            }
            yield()
            assertFalse(asked.isCompleted, "it has to wait for the connect")
            gate.complete(Unit)
            connecting.join()
            withTimeout(10_000) { asked.await() }
        }

        assertFalse(service.wasMadeHere(sam))
        assertFalse(askedDuring(made = true) { error("timed out") })
        assertFalse(askedDuring(made = false) {})
        assertTrue(askedDuring(made = true) {})
        assertTrue(service.wasMadeHere(sam))
        assertFalse(service.wasMadeHere(kim))
    }

    @Test
    fun onlyAConnectionMadeElsewhereIsRefreshedOnItsEvents() = withHarness { h ->
        val bus = EventBus(replay = 3)
        val reads = MutableStateFlow(0)
        val service = h.service(online = "[]", eventBus = bus, circleReads = reads)
        service.connectingHere(sam, made = { true }) {}

        bus.emit(BackendEvent.CircleNetworkEvent.ConnectionRequestFinalized(sam))
        bus.emit(BackendEvent.CircleNetworkEvent.ConnectionRequestAccepted(sam))
        bus.emit(BackendEvent.CircleNetworkEvent.ConnectionRequestFinalized(kim))
        withTimeout(10_000) { reads.first { it > 0 } }
        delay(300)

        assertEquals(1, reads.value)
    }

    private class Harness(
        val dbm: DatabaseManager,
        val cache: ConnectionCacheRepository,
        private val credentialsManager: CredentialsManager,
        private val scope: CoroutineScope,
    ) {
        /** [online] is the circles response body; null makes every connections call fail. Each sign-in's other calls land in its list. */
        fun service(
            online: String?,
            onChat: MutableList<String> = mutableListOf(),
            onContacts: MutableList<String> = mutableListOf(),
            contactsSignedIn: Boolean = true,
            apps: Map<Uuid, MutableList<String>> = emptyMap(),
            refused: Set<String> = emptySet(),
            eventBus: EventBus = EventBus(),
            circleReads: MutableStateFlow<Int> = MutableStateFlow(0),
        ): ConnectionService {
            fun http(calls: MutableList<String>) = HttpClient(MockEngine { req ->
                val json = headersOf("Content-Type", ContentType.Application.Json.toString())
                val path = req.url.encodedPath
                when {
                    online == null -> respondError(HttpStatusCode.InternalServerError)
                    path.endsWith("/circles/with-members") -> respond(online, HttpStatusCode.OK, json).also { circleReads.update { it + 1 } }
                    else -> {
                        if (!path.endsWith("/connected") && !path.endsWith("/blocked")) calls += path.substringAfter("/connections")
                        if (path.substringAfter("/connections") in refused) respondError(HttpStatusCode.InternalServerError)
                        else respond("""{"results":[]}""", HttpStatusCode.OK, json)
                    }
                }
            })
            val appClients = (apps + (CONTACTS_APP.id to onContacts)).mapValues { (id, calls) ->
                val session = AppSession(HomebaseApp(if (id == CONTACTS_APP.id) CONTACTS_APP.slug else "app$id", id))
                if (id != CONTACTS_APP.id || contactsSignedIn) runBlocking {
                    session.show(AppSignIns(OdinId("frodo.test"), mapOf(session.app.slug to AppSignIn("t", Base64.encode(ByteArray(16)), Base64.encode(ByteArray(16))))))
                }
                val http = http(calls)
                AppClient(session, http, InMemoryFileOps(), DriveFileProviderCached(http, session.credentials, InMemoryFileOps()))
            }
            return ConnectionService(
                provider = ConnectionNetworkProvider(http(onChat), credentialsManager),
                eventBus = eventBus,
                scope = scope,
                cache = cache,
                appOf = appClients::get,
            )
        }
    }

    private fun withHarness(block: suspend (Harness) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OdinDatabase.Schema.create(it) }
            val dbm = DatabaseManager({ driver })
            val credentialsManager = CredentialsManager().apply {
                setActiveCredentials(
                    ApiCredentials.create(
                        domain = OdinId("self.homebase.id"),
                        clientAccessToken = "test-token",
                        sharedSecret = SecureByteArray(ByteArray(16)),
                    )
                )
            }
            block(Harness(dbm, ConnectionCacheRepository(dbm, credentialsManager), credentialsManager, scope))
        } finally {
            scope.cancel()
        }
    }
}
