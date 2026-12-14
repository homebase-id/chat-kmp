package id.homebase.core.feed

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.websockets.ConnectionChangeType
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.ServerMetadata
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.files.AppFileMetaData
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.core.feed.services.CanReact
import id.homebase.core.feed.services.DenyReason
import id.homebase.core.feed.services.FeedPermissionService
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostContent
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import id.homebase.core.feed.services.toFeedPostItem
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.http.HttpHeaders
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class FeedPermissionServiceTest {

    private val channelDrive = SystemDriveConstants.publicPostChannelDrive.alias
    private val me = OdinId("me.example.com")
    private val peer = OdinId("peer.example.com")

    // No X-SSE header, so SecurityContextProvider treats the body as plaintext.
    private fun contextJson(permission: String) = """
        {
          "caller": { "odinId": "$me", "securityLevel": "owner" },
          "permissionContext": {
            "permissionGroups": [
              {
                "driveGrants": [
                  {
                    "permissionedDrive": {
                      "drive": {
                        "alias": "$channelDrive",
                        "type": "${FeedProtocol.ChannelDriveType}"
                      },
                      "permission": "$permission"
                    }
                  }
                ]
              }
            ]
          }
        }
    """.trimIndent()

    private fun post(
        author: OdinId? = null,
        reactAccess: ReactAccess = ReactAccess.All,
    ): FeedPostItem {
        val content = OdinSystemSerializer.serialize(
            PostContent(
                version = FeedProtocol.PostVersion,
                id = Uuid.random().toString(),
                channelId = channelDrive.toString(),
                type = PostType.Tweet,
                caption = "hello",
                reactAccess = reactAccess,
            )
        )
        return HomebaseFile(
            fileId = Uuid.random(),
            driveId = channelDrive,
            fileState = FileState.Active,
            fileSystemType = FileSystemType.Standard,
            keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
            fileMetadata = FileMetadata(
                created = UnixTimeUtc(0),
                updated = UnixTimeUtc(0),
                senderOdinId = author,
                originalAuthor = author,
                appData = AppFileMetaData(
                    uniqueId = Uuid.random(),
                    fileType = FeedProtocol.PostFileType,
                    content = content,
                ),
            ),
            serverMetadata = ServerMetadata(),
        ).toFeedPostItem()!!
    }

    private class Fixture(private val engine: MockEngine, credentials: CredentialsManager, scope: CoroutineScope) {
        val eventBus = EventBus()
        val service = FeedPermissionService(
            securityContextProvider = SecurityContextProvider(HttpClient(engine), credentials),
            credentialsManager = credentials,
            eventBus = eventBus,
            scope = scope,
        )
        val requestCount: Int get() = engine.requestHistory.size
    }

    private suspend fun TestScope.fixture(engine: MockEngine, signedIn: Boolean = true): Fixture {
        val credentials = CredentialsManager()
        if (signedIn) {
            credentials.setActiveCredentials(
                ApiCredentials.create(
                    domain = me,
                    clientAccessToken = "test-token",
                    sharedSecret = SecureByteArray(ByteArray(16) { 1 }),
                )
            )
        }
        return Fixture(engine, credentials, backgroundScope).also { runCurrent() }
    }

    private fun okEngine(permission: String = "readwrite") = MockEngine {
        respond(
            content = contextJson(permission),
            status = HttpStatusCode.OK,
            headers = headersOf(HttpHeaders.ContentType, "application/json"),
        )
    }

    @Test
    fun ownPost_readsLocalContext_andIsAllowed() = runTest {
        val f = fixture(okEngine())
        assertEquals(CanReact.All, f.service.canReact(post(author = null)))
        assertEquals(1, f.requestCount, "the local security context must be fetched once")
    }

    @Test
    fun secondCallForSameDrive_doesNotRefetch() = runTest {
        val f = fixture(okEngine())
        f.service.canReact(post(author = null))
        f.service.canReact(post(author = null))
        f.service.canReact(post(author = null))
        assertEquals(1, f.requestCount, "the per-identity context must be cached across posts")
    }

    @Test
    fun reset_dropsCachedContext() = runTest {
        val f = fixture(okEngine())
        f.service.canReact(post(author = null))
        f.service.reset()
        f.service.canReact(post(author = null))
        assertEquals(2, f.requestCount)
    }

    @Test
    fun failedContextFetch_doesNotThrow() = runTest {
        val f = fixture(MockEngine { respondError(HttpStatusCode.InternalServerError) })
        // Own post: the author short-circuit still applies with no context at all.
        assertEquals(CanReact.All, f.service.canReact(post(author = null)))
    }

    @Test
    fun failedContextFetch_isNotCached() = runTest {
        val f = fixture(MockEngine { respondError(HttpStatusCode.InternalServerError) })
        f.service.canReact(post(author = null))
        f.service.canReact(post(author = null))
        assertEquals(2, f.requestCount, "a transient failure must not pin a verdict for the session")
    }

    @Test
    fun signedOut_isNotAuthenticated() = runTest {
        val f = fixture(okEngine(), signedIn = false)
        assertEquals(
            CanReact.Denied(DenyReason.NotAuthenticated),
            f.service.canReact(post(author = null)),
        )
        assertEquals(0, f.requestCount)
    }

    private fun peerEngine(permission: String?, status: HttpStatusCode = HttpStatusCode.OK) = MockEngine { request ->
        assertEquals("/api/v2/peer/$peer/auth/context", request.url.encodedPath)
        if (status != HttpStatusCode.OK) {
            respondError(status)
        } else {
            val body = if (permission == null) """{"caller":{"securityLevel":"connected"}}""" else contextJson(permission)
            respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
    }

    @Test
    fun peerGrantsReactAndComment_isAllowed() = runTest {
        val f = fixture(peerEngine("react,comment"))
        assertEquals(CanReact.All, f.service.canReact(post(author = peer)))
    }

    @Test
    fun peerGrantsCommentOnly_isCommentOnly() = runTest {
        val f = fixture(peerEngine("comment"))
        assertEquals(CanReact.CommentOnly, f.service.canReact(post(author = peer)))
    }

    @Test
    fun peerGrantsNothing_isNotAuthorized() = runTest {
        val f = fixture(peerEngine(null))
        assertEquals(CanReact.Denied(DenyReason.NotAuthorized), f.service.canReact(post(author = peer)))
    }

    @Test
    fun peerFetchFails_isUnknown_andNotCached() = runTest {
        val f = fixture(peerEngine(null, HttpStatusCode.InternalServerError))
        assertEquals(CanReact.Denied(DenyReason.Unknown), f.service.canReact(post(author = peer)))
        f.service.canReact(post(author = peer))
        assertEquals(2, f.requestCount)
    }

    @Test
    fun everyConnectionEvent_dropsThatIdentitysContextOnly() = runTest {
        val f = fixture(peerEngine("react,comment"))
        val events = listOf(
            BackendEvent.CircleNetworkEvent.ConnectionRequestAccepted(acceptedBy = peer),
            BackendEvent.CircleNetworkEvent.ConnectionRequestFinalized(peer),
            BackendEvent.CircleNetworkEvent.IntroductionAccepted(introducerOdinId = OdinId("someone.example.com"), recipient = peer),
            BackendEvent.CircleNetworkEvent.ConnectionChanged(peer.domainName, ConnectionChangeType.CircleGranted, circleId = null),
        )
        f.service.canReact(post(author = peer))
        f.service.canReact(post(author = null))
        val before = f.requestCount
        for (event in events) {
            f.eventBus.emit(event)
            runCurrent()
            f.service.canReact(post(author = peer))
            f.service.canReact(post(author = null))
        }
        assertEquals(before + events.size, f.requestCount, "only the peer whose connection changed is read again")
    }

    @Test
    fun socketBackOnline_dropsEveryContext() = runTest {
        val f = fixture(peerEngine("react,comment"))
        f.service.canReact(post(author = peer))
        f.eventBus.emit(BackendEvent.ConnectionOnline)
        runCurrent()
        f.service.canReact(post(author = peer))
        assertEquals(2, f.requestCount, "events missed while offline aren't replayed")
    }

    @Test
    fun aFailedReadAfterReconnect_keepsTheEarlierVerdict() = runTest {
        var fail = false
        val f = fixture(MockEngine {
            if (fail) respondError(HttpStatusCode.ServiceUnavailable)
            else respond(contextJson("react,comment"), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        })
        assertEquals(CanReact.All, f.service.canReact(post(author = peer)))
        fail = true
        f.eventBus.emit(BackendEvent.ConnectionOnline)
        runCurrent()
        assertEquals(CanReact.All, f.service.canReact(post(author = peer)))
        assertEquals(2, f.requestCount)
    }

    @Test
    fun aConnectionChange_doesNotFallBackToTheOldContext() = runTest {
        var fail = false
        val f = fixture(MockEngine {
            if (fail) respondError(HttpStatusCode.ServiceUnavailable)
            else respond(contextJson("react,comment"), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        })
        f.service.canReact(post(author = peer))
        f.eventBus.emit(BackendEvent.ConnectionOnline)
        runCurrent()
        fail = true
        f.eventBus.emit(BackendEvent.CircleNetworkEvent.ConnectionChanged(peer.domainName, ConnectionChangeType.Disconnected, circleId = null))
        runCurrent()
        assertEquals(CanReact.Denied(DenyReason.Unknown), f.service.canReact(post(author = peer)))
    }

    @Test
    fun aForgetDuringTheFetch_keepsItsAnswerOutOfTheCache() = runTest {
        lateinit var f: Fixture
        var resetOnce = true
        val engine = MockEngine {
            if (resetOnce) { resetOnce = false; f.service.reset() }
            respond(contextJson("react,comment"), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        f = fixture(engine)
        f.service.canReact(post(author = peer))
        f.service.canReact(post(author = peer))
        assertEquals(2, f.requestCount, "an answer fetched across a forget may be stale")
    }

    @Test
    fun forgotten_emitsWhenAContextIsDropped() = runTest {
        val f = fixture(peerEngine("react,comment"))
        val seen = mutableListOf<Int>()
        backgroundScope.launch { f.service.forgotten.collect { seen += it } }
        runCurrent()
        f.eventBus.emit(BackendEvent.CircleNetworkEvent.ConnectionRequestAccepted(acceptedBy = peer))
        runCurrent()
        assertEquals(2, seen.size, "an open post must hear that its grants may have changed")
    }

    @Test
    fun peerRouteMissingOnOlderServer_isUnknown() = runTest {
        val f = fixture(peerEngine(null, HttpStatusCode.NotFound))
        assertEquals(CanReact.Denied(DenyReason.Unknown), f.service.canReact(post(author = peer)))
    }

    @Test
    fun peerContext_isCachedPerAuthor() = runTest {
        val f = fixture(peerEngine("react,comment"))
        f.service.canReact(post(author = peer))
        f.service.canReact(post(author = peer))
        assertEquals(1, f.requestCount)
    }

    @Test
    fun peerAuthoredPostWithReactAccessOff_isDisabledOnPost() = runTest {
        val f = fixture(peerEngine("react,comment"))
        assertEquals(
            CanReact.Denied(DenyReason.DisabledOnPost),
            f.service.canReact(post(author = peer, reactAccess = ReactAccess.None)),
        )
    }

    @Test
    fun selfAndPeer_useSeparateRoutes_andReset_dropsPeerEntries() = runTest {
        val paths = mutableListOf<String>()
        val engine = MockEngine { request ->
            paths += request.url.encodedPath
            respond(contextJson("react,comment"), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        val f = fixture(engine)
        f.service.canReact(post(author = null))
        f.service.canReact(post(author = peer))
        assertEquals(listOf("/api/v2/auth/context", "/api/v2/peer/$peer/auth/context"), paths)
        f.service.reset()
        f.service.canReact(post(author = peer))
        assertEquals(3, f.requestCount)
    }
}
