package id.homebase.core.session

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import id.homebase.api.diagnostics.BgTrace
import id.homebase.api.youauth.AppSession
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.api.youauth.YouAuthState
import id.homebase.core.App
import id.homebase.core.config.MINI_APPS
import id.homebase.core.feed.FeedTestEnv
import id.homebase.core.feed.recording
import id.homebase.core.unwired
import id.homebase.photobase.backup.PhotoBackupEntry
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import org.koin.compose.KoinContext
import org.koin.dsl.module

private class Window : LifecycleOwner, ViewModelStoreOwner {
    override val lifecycle = LifecycleRegistry.createUnsafe(this)
    override val viewModelStore = ViewModelStore()
}

/** The real [App] on its real object graph: what it tells the socket and the backup about being in front. */
@OptIn(ExperimentalTestApi::class, DelicateCoilApi::class)
class AppReportsOnceTest {
    private val transitions = CopyOnWriteArrayList<String>()
    private val backupCalls = CopyOnWriteArrayList<String>()
    private val logWriters = Logger.config.logWriterList

    @BeforeTest
    fun setUp() = Logger.setLogWriters(
        logWriters + object : LogWriter() {
            override fun log(severity: Severity, message: String, tag: String, throwable: Throwable?) {
                if (tag == BgTrace.TAG && message.startsWith("transition ")) transitions += message.split(" ")[1]
            }
        },
    )

    @AfterTest
    fun tearDown() {
        Logger.setLogWriters(logWriters)
        // The app's image loader installs itself as Coil's singleton; later tests must not get this one.
        SingletonImageLoader.reset()
    }

    // Asked for its controller at every call, because it never gets one.
    private val backup = PhotoBackupEntry {
        backupCalls += Throwable().stackTrace.first { it.className.endsWith(".AppViewModel") }.methodName
        error("no backup here")
    }

    // Without its constructor, which would sign in with what the desktop app on this computer has stored.
    private val signInUnderWay = unwired<YouAuthFlowManager>().also { manager ->
        mapOf("authState" to MutableStateFlow<YouAuthState>(YouAuthState.Initializing), "replacedSignIns" to MutableSharedFlow<Any>()).forEach { (name, flow) ->
            YouAuthFlowManager::class.java.getDeclaredField(name).apply { isAccessible = true }.set(manager, flow)
        }
    }

    @Suppress("DEPRECATION")
    @Test
    fun theSessionOpeningAfterTheFirstCompositionIsNotLeavingTheApp() = runBlocking {
        val http = recording(mutableListOf())
        val window = Window().apply { lifecycle.currentState = Lifecycle.State.RESUMED }
        FeedTestEnv(TestScope()).withApp(chatHttp = http, appHttp = http, signedIn = MINI_APPS.map { AppSession(it.app) }) { koin ->
            koin.loadModules(listOf(module { single { backup }; single { signInUnderWay } }))
            val session = koin.get<IdentitySessionScope>()
            runComposeUiTest {
                mainClock.autoAdvance = false
                setContent {
                    KoinContext(koin) {
                        CompositionLocalProvider(LocalLifecycleOwner provides window, LocalViewModelStoreOwner provides window) { App() }
                    }
                }
                mainClock.advanceTimeBy(500)
                assertEquals(listOf("onVisible"), backupCalls.toList())

                session.open("frodo.dotyou.cloud")
                mainClock.advanceTimeBy(500)

                assertTrue(session.isOpen)
                assertEquals(emptyList(), transitions.toList())
                assertEquals(listOf("onVisible"), backupCalls.toList())

                runOnUiThread { window.lifecycle.currentState = Lifecycle.State.CREATED }
                runOnUiThread { window.lifecycle.currentState = Lifecycle.State.RESUMED }

                assertEquals(listOf("fg->bg", "bg->fg"), transitions.toList())
                assertEquals(listOf("onVisible", "onHidden", "onVisible"), backupCalls.toList())
            }
            window.viewModelStore.clear()
        }
    }
}
