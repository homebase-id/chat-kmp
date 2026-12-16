package id.homebase.core.ui.screens.privatedrive

import id.homebase.api.common.OdinId
import id.homebase.api.storage.KeyValueStore
import id.homebase.api.storage.SecureRead
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.AppSignInKeeper
import id.homebase.core.config.FEED_APP
import id.homebase.core.config.FEED_MINI_APP
import id.homebase.core.config.MiniApp
import id.homebase.core.privatedrive.SetUpOutcome
import id.homebase.core.privatedrive.SignInPages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

// A press or sign-in again still reading the stored sign-in when the last screen closes opens no page later.
class AppSetUpClosedTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val session = AppSession(FEED_APP)
    private val reading = CountDownLatch(1)
    private val unlock = CountDownLatch(1)
    private val keychain = object : KeyValueStore {
        override fun get(key: String): String? = null
        override fun put(key: String, value: String) {}
        override fun remove(key: String) {}
        override fun read(key: String): SecureRead {
            reading.countDown()
            unlock.await(10, TimeUnit.SECONDS)
            return SecureRead.Missing
        }
    }
    private val opened = AtomicInteger()
    private val pages = object : SignInPages {
        override suspend fun signInAgain(open: suspend (url: String) -> Unit, failed: suspend () -> Unit): Boolean {
            opened.incrementAndGet()
            return false
        }

        override suspend fun setUp(app: MiniApp, session: AppSession, open: suspend (url: String) -> Unit, failed: suspend () -> Unit): SetUpOutcome {
            opened.incrementAndGet()
            return SetUpOutcome.Cancelled
        }
    }

    @BeforeTest
    fun setUp() = Dispatchers.setMain(main)

    @AfterTest
    fun tearDown() {
        unlock.countDown()
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        Dispatchers.resetMain()
        main.close()
    }

    // The keeper holds its lock reading the keychain, so the app's ready() waits on it.
    private fun keychainBusy(): Thread {
        val keeper = AppSignInKeeper(listOf(session), keychain, readOld = { null }, removeOld = {}, deleteLater = {})
        return thread { runBlocking { keeper.load(OdinId("frodo.example.com")) } }.also { reading.await(10, TimeUnit.SECONDS) }
    }

    private fun closedWhileReading(otherUses: Int = 0, start: (AppSetUp) -> Unit): Int = runBlocking {
        val setUp = AppSetUp(FEED_MINI_APP, session, pages, scope)
        withTimeout(5.seconds) { setUp.needsSetUp.first { it } }
        val load = keychainBusy()

        withContext(main) {
            repeat(otherUses + 1) { setUp.used() }
            start(setUp)
        }
        delay(200)
        withContext(main) { setUp.closed() }
        unlock.countDown()
        load.join(5_000)
        delay(300)

        assertTrue(session.needsSetUp.value, "the keychain was read: a press still running would open the set-up page now")
        opened.get()
    }

    @Test
    fun aPressReadingTheStoredSignInIsStopped() {
        var pressed = false
        assertEquals(0, closedWhileReading { it.press { pressed = true } })
        assertEquals(false, pressed)
    }

    @Test
    fun aBannerLeftWhileItsSignInAgainReadsTheStoredSignInOpensNoPage() {
        assertEquals(0, closedWhileReading { it.signInAgain() })
    }

    @Test
    fun aSignInAgainKeepsGoingWhileAnotherScreenStillUsesTheApp() {
        assertEquals(1, closedWhileReading(otherUses = 1) { it.signInAgain() })
    }
}
