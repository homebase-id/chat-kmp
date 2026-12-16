package id.homebase.core.feed

import id.homebase.core.ui.screens.feed.following.FollowGraph
import id.homebase.api.client.follow.FollowNotificationType
import id.homebase.api.client.follow.FollowProvider
import id.homebase.api.client.follow.FollowRequest
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.youauth.AppClient
import id.homebase.api.youauth.AppClients
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import id.homebase.api.youauth.AppSignInKeeper
import id.homebase.api.storage.KeyValueStore
import id.homebase.api.storage.SecureRead
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.first
import id.homebase.core.config.FEED_APP
import id.homebase.core.di.allModules
import id.homebase.core.feed.services.CanReact
import id.homebase.core.feed.services.ChannelPostQueryService
import id.homebase.core.feed.services.DenyReason
import id.homebase.core.feed.services.FeedPermissionService
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostCommentsService
import id.homebase.core.feed.services.PostReactionService
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.koin.core.Koin
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** Feed's reads of what others post, the grants that decide what it may do there, and following, go on Feed's own sign-in. */
class FeedReadsOnFeedSignInTest {

    private val channelDrive = SystemDriveConstants.publicPostChannelDrive.alias
    private val feedDrive = SystemDriveConstants.feedDrive.alias
    private val author = OdinId("sam.example.com")

    private fun recording(into: MutableList<Pair<String, String?>>, onRequest: () -> Unit = {}) = HttpClient(MockEngine { request ->
        synchronized(into) { into += request.url.encodedPath to request.headers[HttpHeaders.Authorization] }
        onRequest()
        respondError(HttpStatusCode.InternalServerError)
    })

    private val feedRequests = mutableListOf<Pair<String, String?>>()
    private val chatRequests = mutableListOf<Pair<String, String?>>()
    private val firstFeedRequest = CompletableDeferred<Unit>()
    private val feedHttp = recording(feedRequests) { firstFeedRequest.complete(Unit) }
    private val feed = AppSession(FEED_APP)
    private val feedSignIns = AppSignIns(
        OdinId("test.example.com"),
        mapOf("feed" to AppSignIn("feed-token", Base64.encode(ByteArray(16) { 2 }), Base64.encode(ByteArray(32) { 3 }))),
    )

    private fun runWithFeedReads(signedIn: Boolean = true, body: suspend (Koin) -> Unit) = runTest {
        val env = FeedTestEnv(this)
        env.login()
        if (signedIn) feed.show(feedSignIns)
        val apps = AppClients(mapOf(FEED_APP.slug to AppClient(feed, feedHttp, env.fileOps, DriveFileProviderCached(feedHttp, env.credentialsManager, env.fileOps))))
        val app = koinApplication(createEagerInstances = false) {
            modules(
                allModules + module {
                    single { recording(chatRequests) }
                    single { env.databaseManager }
                    single { env.credentialsManager }
                    single { env.eventBus }
                    single { env.outboxSync }
                    single { env.uploadService }
                    single { env.optimisticWriter }
                    single<FileOperationsProvider> { env.fileOps }
                    single<CoroutineScope> { env.scope }
                    single { env.userPreferences }
                    single { env.peerCommentsDisk }
                    single { apps }
                },
            )
        }
        try {
            body(app.koin)
        } finally {
            app.close()
            env.close()
        }
    }

    private fun followedPost() = FeedPostItem(
        id = Uuid.random(),
        fileId = Uuid.random(),
        globalTransitId = Uuid.random(),
        driveId = feedDrive,
        keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16))),
        payloads = emptyList(),
        caption = "",
        type = PostType.Tweet,
        channelId = channelDrive.toString(),
        slug = "",
        reactAccess = ReactAccess.All,
        embeddedPost = null,
        userDateMs = 0,
        createdMs = 0,
        previewThumbnail = null,
        reactionPreview = null,
        senderOdinId = author,
        originalAuthor = author,
        versionTag = null,
        ownReactions = emptyList(),
        commentCount = 0,
        isEncrypted = false,
        acl = null,
    )

    private suspend fun awaitFeedRequest() = withContext(Dispatchers.Default) { withTimeout(5_000) { firstFeedRequest.await() } }

    private fun assertOnlyFeedsToken(route: String) {
        val sent = synchronized(feedRequests) { feedRequests.toList() }
        assertTrue(sent.any { route in it.first }, "no $route read on Feed's sign-in: $sent")
        assertTrue(sent.all { it.second == "Bearer feed-token" }, "$sent")
        assertEquals(emptyList(), synchronized(chatRequests) { chatRequests.toList() }, "read on Chat's sign-in")
    }

    // A start before first unlock can't read the keychain; it opens again before Feed's first read.
    private suspend fun startWithALockedKeychain() {
        val keychain = object : KeyValueStore {
            var locked = true
            override fun get(key: String) = Json.encodeToString(AppSignIns.serializer(), feedSignIns)
            override fun put(key: String, value: String) {}
            override fun remove(key: String) {}
            override fun read(key: String) = if (locked) SecureRead.Unavailable(IllegalStateException("locked")) else SecureRead.Found(get(key))
        }
        AppSignInKeeper(listOf(feed), keychain, readOld = { null }, removeOld = {}, deleteLater = {}).load(feedSignIns.identity)
        keychain.locked = false
    }

    @Test
    fun aRemoteChannelIsReadOnFeedsSignIn() = runWithFeedReads { koin ->
        runCatching { koin.get<ChannelPostQueryService>().getPosts(channelId = channelDrive, ownerOdinId = author) }

        assertOnlyFeedsToken("/peer/${author.domainName}/drives/$channelDrive/query-batch")
    }

    @Test
    fun aFollowedPostsCommentsAreReadOnFeedsSignIn() = runWithFeedReads { koin ->
        koin.get<PostCommentsService>().commentsFor(followedPost())
        awaitFeedRequest()

        assertOnlyFeedsToken("/peer/${author.domainName}/drives/$channelDrive/query-batch")
    }

    @Test
    fun aFollowedPostsReactionsAreReadOnFeedsSignIn() = runWithFeedReads { koin ->
        runCatching { koin.get<PostReactionService>().listReactors(followedPost()) }

        assertOnlyFeedsToken("/peer/${author.domainName}/")
    }

    @Test
    fun theAuthorsGrantIsReadOnFeedsSignIn() = runWithFeedReads { koin ->
        koin.get<FeedPermissionService>().canReact(followedPost())

        assertOnlyFeedsToken("/peer/${author.domainName}/")
    }

    @Test
    fun followingAndTheFollowListsAreOnFeedsSignIn() = runWithFeedReads { koin ->
        val follows = koin.get<FollowProvider>()
        runCatching { follows.follow(FollowRequest(odinId = author, notificationType = FollowNotificationType.AllNotifications)) }
        runCatching { follows.fetchFollowing() }
        runCatching { follows.getFollower(author) }

        assertOnlyFeedsToken("/followers/follow")
        assertOnlyFeedsToken("/followers/identities-i-follow")
        assertOnlyFeedsToken("/followers/follower")
    }

    @Test
    fun followListsThatFailedBeforeSetUpLoadOnceFeedSignsIn() = runWithFeedReads(signedIn = false) { koin ->
        val graph = koin.get<FollowGraph>()
        graph.ensureLoaded()
        withContext(Dispatchers.Default) { withTimeout(5_000) { graph.state.first { it.errorMessage != null } } }
        assertTrue(graph.needsSetUp.value || !feed.signedIn)
        assertEquals(emptyList(), synchronized(feedRequests) { feedRequests.toList() })

        feed.show(feedSignIns)
        awaitFeedRequest()

        // The two lists load together and the first failure cancels the other, so either may be the one sent.
        assertOnlyFeedsToken("/followers/")
    }

    @Test
    fun aSignInALockedStartCouldntReadIsReadAgainByFeedsFirstRead() = runWithFeedReads(signedIn = false) { koin ->
        startWithALockedKeychain()

        runCatching { koin.get<ChannelPostQueryService>().getPosts(channelId = channelDrive, ownerOdinId = author) }

        assertOnlyFeedsToken("/peer/${author.domainName}/drives/$channelDrive/query-batch")
    }

    @Test
    fun aSignInALockedStartCouldntReadIsReadAgainByTheFirstFollowListRead() = runWithFeedReads(signedIn = false) { koin ->
        startWithALockedKeychain()

        runCatching { koin.get<FollowProvider>().fetchFollowing() }

        assertOnlyFeedsToken("/followers/identities-i-follow")
    }

    @Test
    fun aNewFeedSignInAsksAgainWhatTheGrantsAnswered() = runWithFeedReads(signedIn = false) { koin ->
        val permissions = koin.get<FeedPermissionService>()
        val before = permissions.forgotten.first()
        assertEquals(CanReact.Denied(DenyReason.Unknown), permissions.canReact(followedPost()))

        feed.show(feedSignIns)

        withTimeout(5_000) { permissions.forgotten.first { it != before } }
        permissions.canReact(followedPost())
        assertOnlyFeedsToken("/peer/${author.domainName}/")
    }

    @Test
    fun withoutFeedsSignInItsReadsFailBeforeAnyRequest() = runWithFeedReads(signedIn = false) { koin ->
        val post = followedPost()
        assertTrue(runCatching { koin.get<ChannelPostQueryService>().getPosts(channelId = channelDrive, ownerOdinId = author) }.isFailure)
        assertTrue(runCatching { koin.get<PostReactionService>().listReactors(post) }.isFailure)
        assertEquals(
            CanReact.Denied(DenyReason.Unknown),
            koin.get<FeedPermissionService>().canReact(post),
        )
        val self = OdinId("test.example.com")
        assertEquals(CanReact.All, koin.get<FeedPermissionService>().canReact(post.copy(senderOdinId = self, originalAuthor = self)))

        assertEquals(emptyList(), synchronized(feedRequests) { feedRequests.toList() })
        assertEquals(emptyList(), synchronized(chatRequests) { chatRequests.toList() })
    }
}
