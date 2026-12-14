package id.homebase.core.ui.screens.feed

import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import id.homebase.api.youauth.SecurityContextProvider
import id.homebase.chat.conversationlist.ExtendPermissionViewModel
import id.homebase.core.config.FEED_APP
import id.homebase.core.config.getFeedAppPermissionExtensionConfig
import id.homebase.core.feed.MapBackedSettings
import id.homebase.core.settings.UserPreferences
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

@OptIn(ExperimentalCoroutinesApi::class)
class FeedViewModelSignInTest {
    private val dispatcher = StandardTestDispatcher()
    private val feed = AppSession(FEED_APP)

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private suspend fun signInFeed(token: String) = feed.show(
        AppSignIns(
            OdinId("frodo.baggins.demo.rocks"),
            mapOf("feed" to AppSignIn(token, Base64.encode(ByteArray(16) { 2 }), Base64.encode(ByteArray(32) { 3 }))),
        ),
    )

    @Test
    fun theOldWebFeedTakesFeedsNewSignIn() = runTest(dispatcher) {
        val checked = CompletableDeferred<Unit>()
        val check = ExtendPermissionViewModel(
            SecurityContextProvider(
                HttpClient(MockEngine { checked.complete(Unit); respondError(HttpStatusCode.NotFound) }),
                feed.credentials,
            ),
            feed.credentials,
            EventBus(),
            getFeedAppPermissionExtensionConfig(),
            autoCheck = false,
        )
        val viewModel = FeedViewModel(feed, UserPreferences(MapBackedSettings()), check)
        viewModel.updateSystemDarkMode(false)
        advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.error, "before Feed's Set up")

        signInFeed("first-token")
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.injectionScript!!.contains("first-token"))
        // The check's request runs on the HTTP engine's own thread.
        withContext(Dispatchers.Default) { withTimeout(5.seconds) { checked.await() } }

        signInFeed("second-token")
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.injectionScript!!.contains("second-token"))
        assertFalse(viewModel.uiState.value.injectionScript!!.contains("first-token"))
    }
}
