package id.homebase.core.ui.screens.feed

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.common.OdinId
import id.homebase.api.common.SecureByteArray
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import id.homebase.core.config.FEED_APP
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class ArticleWebRetryTest {
    private val dispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private val feed = AppSession(FEED_APP)
    private val chat = CredentialsManager().apply {
        runBlocking { setActiveCredentials(ApiCredentials.create(OdinId("frodo.baggins.demo.rocks"), "chat-token", SecureByteArray(ByteArray(16)))) }
    }

    private suspend fun signInFeed(token: String = "feed-token") = feed.show(
        AppSignIns(
            OdinId("frodo.baggins.demo.rocks"),
            mapOf("feed" to AppSignIn(token, Base64.encode(ByteArray(16) { 2 }), Base64.encode(ByteArray(32) { 3 }))),
        ),
    )

    @Test
    fun beforeFeedsSetUpThePageSaysSo() = runTest(dispatcher) {
        val viewModel = ArticleWebViewModel(feed, chat, inBrowser = false)
        viewModel.load(article(), isDark = false)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.url)
        assertNotNull(viewModel.uiState.value.error)
    }

    @Test
    fun theOpenPageTakesFeedsNewSignIn() = runTest(dispatcher) {
        signInFeed()
        val viewModel = ArticleWebViewModel(feed, chat, inBrowser = false)
        viewModel.load(article(), isDark = false)
        advanceUntilIdle()

        signInFeed("renewed-token")
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.injectionScript!!.contains("renewed-token"))
    }

    @Test
    fun inTheBrowserTheArticleOpensBeforeFeedsSetUpAndCarriesNoToken() = runTest(dispatcher) {
        val viewModel = ArticleWebViewModel(feed, chat, inBrowser = true)
        viewModel.load(article(), isDark = false)
        advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.url)
        assertNull(viewModel.uiState.value.injectionScript)
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun retryAfterAPageErrorClearsTheError() = runTest(dispatcher) {
        signInFeed()
        val viewModel = ArticleWebViewModel(feed, chat, inBrowser = false)
        val post = article()
        viewModel.load(post, isDark = false)
        advanceUntilIdle()
        val url = assertNotNull(viewModel.uiState.value.url)
        assertTrue(viewModel.uiState.value.injectionScript!!.contains("feed-token"), "signed in as Feed")

        viewModel.onPageStarted()
        viewModel.onPageError("net::ERR_INTERNET_DISCONNECTED")
        assertEquals("net::ERR_INTERNET_DISCONNECTED", viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.isLoading)

        viewModel.load(post, isDark = false)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.error)
        assertEquals(url, viewModel.uiState.value.url)
    }

    private fun article() = FeedPostItem(
        id = Uuid.random(),
        fileId = Uuid.random(),
        globalTransitId = null,
        driveId = Uuid.random(),
        keyHeader = KeyHeader.empty(),
        payloads = emptyList(),
        caption = "",
        type = PostType.Article,
        channelId = Uuid.random().toString(),
        slug = "post",
        reactAccess = ReactAccess.All,
        embeddedPost = null,
        userDateMs = 0,
        createdMs = 0,
        previewThumbnail = null,
        reactionPreview = null,
        senderOdinId = null,
        originalAuthor = null,
        versionTag = null,
        ownReactions = emptyList(),
        commentCount = 0,
        isEncrypted = false,
        acl = null,
    )
}
