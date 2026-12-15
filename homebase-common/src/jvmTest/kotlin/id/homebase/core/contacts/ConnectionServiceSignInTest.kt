package id.homebase.core.contacts

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.connections.ConnectionNetworkProvider
import id.homebase.api.client.connections.CreateAppCircleRequest
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.sync.database.OdinDatabase
import id.homebase.core.config.CONTACTS_APP
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class ConnectionServiceSignInTest {

    private val contactsCircle = Uuid.random()
    private val momentsCircle = Uuid.random()
    private val sam = OdinId("sam.homebase.id")

    private val circlesJson = """[
        {"circle":{"id":"${contactsCircle.toHexString()}","name":"Friends","appId":"${CONTACTS_APP.id}"},"members":[]},
        {"circle":{"id":"${momentsCircle.toHexString()}","name":"Moments","appId":"${Uuid.random()}"},"members":[]}
    ]"""

    private fun recording(paths: MutableList<String>) = HttpClient(MockEngine { req ->
        val json = headersOf("Content-Type", ContentType.Application.Json.toString())
        val path = req.url.encodedPath
        if (path.endsWith("/circles/with-members")) return@MockEngine respond(circlesJson, HttpStatusCode.OK, json)
        if (!path.endsWith("/connected") && !path.endsWith("/blocked")) paths += path.substringAfter("/connections")
        respond("""{"results":[]}""", HttpStatusCode.OK, json)
    })

    @Test
    fun aCircleChangesOnItsOwningAppsSignInAndANewCircleOrAReviewOnContacts() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { OdinDatabase.Schema.create(it) }
            val credentials = CredentialsManager().apply {
                setActiveCredentials(ApiCredentials.create(domain = OdinId("self.homebase.id"), clientAccessToken = "test-token", sharedSecret = SecureByteArray(ByteArray(16))))
            }
            val onChat = mutableListOf<String>()
            val onContacts = mutableListOf<String>()
            val service = ConnectionService(
                provider = ConnectionNetworkProvider(recording(onChat), credentials),
                eventBus = EventBus(),
                scope = scope,
                cache = ConnectionCacheRepository(DatabaseManager({ driver }), credentials),
                asContacts = ConnectionNetworkProvider(recording(onContacts), credentials),
            )
            service.refresh()
            onChat.clear()
            onContacts.clear()

            fun calls(block: suspend () -> Unit) = runBlocking { runCatching { block() } }
            calls { service.addToCircle(contactsCircle, sam) }
            calls { service.removeFromCircle(contactsCircle, sam) }
            calls { service.addToCircle(momentsCircle, sam) }
            calls { service.removeFromCircle(momentsCircle, sam) }
            calls { service.createCircle(CreateAppCircleRequest(name = "Book club", slug = "book-club")) }
            calls { service.reviewConnection(sam, listOf(contactsCircle, momentsCircle)) }

            assertEquals(listOf("/circles/add", "/circles/revoke", "/circles/create", "/review"), onContacts)
            assertEquals(listOf("/circles/add", "/circles/revoke"), onChat)
        } finally {
            scope.cancel()
        }
    }
}
