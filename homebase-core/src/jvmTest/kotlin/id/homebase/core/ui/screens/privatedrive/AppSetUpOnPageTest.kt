package id.homebase.core.ui.screens.privatedrive

import id.homebase.api.common.OdinId
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignIn
import id.homebase.api.youauth.AppSignIns
import id.homebase.core.config.FEED_APP
import id.homebase.core.config.FEED_MINI_APP
import id.homebase.core.config.MiniApp
import id.homebase.core.privatedrive.SetUpOutcome
import id.homebase.core.privatedrive.SignInPages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executors
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

// The gate doesn't count a screen dropped while the user is on the set-up page as leaving.
class AppSetUpOnPageTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val session = AppSession(FEED_APP)
    private var failSetUp = false
    private val pages = object : SignInPages {
        override suspend fun signInAgain(open: suspend (url: String) -> Unit, failed: suspend () -> Unit) = false

        override suspend fun setUp(app: MiniApp, session: AppSession, open: suspend (url: String) -> Unit, failed: suspend () -> Unit): SetUpOutcome {
            if (failSetUp) {
                failed()
                return SetUpOutcome.Failed
            }
            open("https://frodo.example.com/owner/appreg")
            awaitCancellation()
        }
    }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(main)

    @AfterTest
    fun tearDown() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        Dispatchers.resetMain()
        main.close()
    }

    private suspend fun onThePage(): AppSetUp {
        val setUp = AppSetUp(FEED_MINI_APP, session, pages, scope)
        scope.launch { setUp.openSignIn.collect {} }
        withContext(main) { setUp.press {} }
        withTimeout(5.seconds) { setUp.onPage.first { it } }
        return setUp
    }

    @Test
    fun aSignInEndsIt() = runBlocking<Unit> {
        val setUp = onThePage()

        session.show(
            AppSignIns(
                OdinId("frodo.example.com"),
                mapOf("feed" to AppSignIn("feed-token", Base64.encode(ByteArray(16) { 2 }), Base64.encode(ByteArray(32) { 3 }))),
            ),
        )

        withTimeout(5.seconds) { setUp.onPage.first { !it } }
    }

    @Test
    fun comingBackEndsIt() = runBlocking<Unit> {
        val setUp = onThePage()

        setUp.returned()

        withTimeout(5.seconds) { setUp.onPage.first { !it } }
    }

    @Test
    fun aFailureEndsIt() = runBlocking<Unit> {
        val setUp = onThePage()
        setUp.returned()
        failSetUp = true

        withContext(main) { setUp.press {} }

        withTimeout(5.seconds) { setUp.failed.first { it } }
        withTimeout(5.seconds) { setUp.onPage.first { !it } }
    }
}
