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
    fun anUnreviewLeavingCirclesTakesThemOutOnEachOwnersSignInOrChatsThenClearsOnContacts() = withHarness { h ->
        val vault = Uuid.random()
        val emergency = Uuid.random()
        val location = Uuid.random()
        val onChat = mutableListOf<String>()
        val onContacts = mutableListOf<String>()
        val onLocation = mutableListOf<String>()
        val service = h.service(
            online = """[
                {"circle":{"id":"${vault.toHexString()}","name":"Vault","appId":"${Uuid.random()}"},"members":[]},
                {"circle":{"id":"${emergency.toHexString()}","name":"Emergency","appId":"$location"},"members":[]}
            ]""",
            onChat = onChat,
            onContacts = onContacts,
            apps = mapOf(location to onLocation),
        )

        service.clearReviewLeavingCircles(sam, listOf(BlockingCircle(vault.toString(), "Vault"), BlockingCircle(emergency.toString(), "Emergency")))

        assertEquals(listOf("/circles/revoke"), onChat)
        assertEquals(listOf("/circles/revoke"), onLocation)
        assertEquals(listOf("/review/clear"), onContacts)
    }

    @Test
    fun aRemovalThatFailsStopsTheRestAndTheReviewIsAskedAgainSoItNamesWhatsLeft() = withHarness { h ->
        val first = Uuid.random()
        val second = Uuid.random()
        val onChat = mutableListOf<String>()
        val onContacts = mutableListOf<String>()
        val service = h.service(
            online = """[
                {"circle":{"id":"${first.toHexString()}","name":"Vault","appId":"${Uuid.random()}"},"members":[]},
                {"circle":{"id":"${second.toHexString()}","name":"Feed","appId":"${Uuid.random()}"},"members":[]}
            ]""",
            onChat = onChat,
            onContacts = onContacts,
            refused = setOf("/circles/revoke"),
        )

        service.clearReviewLeavingCircles(sam, listOf(BlockingCircle(first.toString(), "Vault"), BlockingCircle(second.toString(), "Feed")))

        assertEquals(listOf("/circles/revoke"), onChat)
        assertEquals(listOf("/review/clear"), onContacts)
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
        ): ConnectionService {
            fun http(calls: MutableList<String>) = HttpClient(MockEngine { req ->
                val json = headersOf("Content-Type", ContentType.Application.Json.toString())
                val path = req.url.encodedPath
                when {
                    online == null -> respondError(HttpStatusCode.InternalServerError)
                    path.endsWith("/circles/with-members") -> respond(online, HttpStatusCode.OK, json)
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
                eventBus = EventBus(),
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
