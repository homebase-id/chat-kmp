package id.homebase.core.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.dsl.viewModel
import org.koin.core.scope.Scope
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Stands in for a view model whose init loads the identity's data, as ContactBookViewModel's does. */
private class IdentityProbe(session: IdentitySessionScope) : ViewModel() {
    val identityAtInit: String? = session.identity
    var cleared = false
    override fun onCleared() { cleared = true }
}

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class IdentityViewModelStoreTest {

    private val main = StandardTestDispatcher()
    private lateinit var session: IdentitySessionScope
    private var built = 0
    private val window = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
    private val shown = mutableStateOf(true)
    private var probe: IdentityProbe? = null
    // Stands in for a collector that has moved on to another session before the store's has.
    private val laggingCollector = mutableStateOf<Scope?>(null)
    private lateinit var koin: Koin

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(main)
        koin = startKoin { modules(module { viewModel { IdentityProbe(get()).also { built++ } } }) }.koin
        session = IdentitySessionScope(koin)
        koin.loadModules(listOf(module { single { session } }))
    }

    @AfterTest
    fun tearDown() {
        window.viewModelStore.clear()
        stopKoin()
        Dispatchers.resetMain()
    }

    @Composable
    private fun ProbeHost() {
        CompositionLocalProvider(LocalViewModelStoreOwner provides window) {
            if (shown.value) {
                val scope by session.currentScope.collectAsState()
                probe = rememberIdentityViewModelStoreOwner(laggingCollector.value ?: scope).identityViewModel<IdentityProbe>()
            }
        }
    }

    private fun ComposeUiTest.settle() {
        main.scheduler.runCurrent()
        waitForIdle()
    }

    private fun ComposeUiTest.signedInProbe(): IdentityProbe {
        session.open("frodo.dotyou.cloud")
        setContent { ProbeHost() }
        settle()
        return assertNotNull(probe)
    }

    @Test
    fun `nothing is built while signed out, and the first one sees the signed-in identity`() = runComposeUiTest {
        setContent { ProbeHost() }
        settle()
        assertNull(probe)
        assertEquals(0, built, "a view model built while signed out loads with no credentials")

        session.open("frodo.dotyou.cloud")
        settle()
        assertEquals("frodo.dotyou.cloud", assertNotNull(probe).identityAtInit)
        assertEquals(1, built)
    }

    @Test
    fun `signing out off the main thread clears the identity's view models`() = runComposeUiTest {
        val first = signedInProbe()

        runBlocking(Dispatchers.Default) { session.close() }
        assertFalse(first.cleared, "cleared on the closing thread, not the main one")
        settle()
        assertTrue(first.cleared)
        assertNull(probe)
    }

    @Test
    fun `an identity switch builds a fresh view model and clears the old one`() = runComposeUiTest {
        val frodo = signedInProbe()

        session.open("sam.dotyou.cloud")
        settle()
        assertTrue(frodo.cleared)
        assertEquals("sam.dotyou.cloud", assertNotNull(probe).identityAtInit)
    }

    @Test
    fun `a store made for one session is never handed out for another`() = runComposeUiTest {
        signedInProbe()

        laggingCollector.value = koin.createScope("identity:sam.dotyou.cloud#9", IdentitySessionQualifier)
        waitForIdle()
        assertNull(probe)
    }

    @Test
    fun `leaving the composition keeps the view model, as an Android configuration change does`() = runComposeUiTest {
        val first = signedInProbe()

        shown.value = false
        settle()
        shown.value = true
        settle()
        assertSame(first, probe)
        assertFalse(first.cleared)
        assertEquals(1, built)
    }

    @Test
    fun `clearing the window's store clears them, as a finished Android activity does`() = runComposeUiTest {
        val first = signedInProbe()

        shown.value = false
        settle()
        window.viewModelStore.clear()
        assertTrue(first.cleared)
    }
}
