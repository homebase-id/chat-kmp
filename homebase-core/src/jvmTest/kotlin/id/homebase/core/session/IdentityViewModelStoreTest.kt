package id.homebase.core.session

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.ViewModel
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Stands in for a view model whose init loads the identity's data, as ContactBookViewModel's does. */
private class IdentityProbe(session: IdentitySessionScope) : ViewModel() {
    val identityAtInit: String? = session.identity
    var cleared = false
    override fun onCleared() { cleared = true }
}

@OptIn(ExperimentalTestApi::class)
class IdentityViewModelStoreTest {

    private lateinit var koin: Koin
    private lateinit var session: IdentitySessionScope
    private var built = 0

    @BeforeTest
    fun setUp() {
        koin = startKoin {
            modules(module {
                viewModel { IdentityProbe(get()).also { built++ } }
                scope(IdentitySessionQualifier) { identityViewModelStore() }
            })
        }.koin
        session = IdentitySessionScope(koin)
        koin.loadModules(listOf(module { single { session } }))
    }

    @AfterTest
    fun tearDown() = stopKoin()

    private val shown = mutableStateOf(true)
    private var probe: IdentityProbe? = null

    @Composable
    private fun ProbeHost() {
        if (shown.value) {
            val scope by session.currentScope.collectAsState()
            probe = rememberIdentityViewModelStoreOwner(scope)?.let { koinViewModel<IdentityProbe>(viewModelStoreOwner = it) }
        }
    }

    @Test
    fun `nothing is built while signed out, and the first one sees the signed-in identity`() = runComposeUiTest {
        setContent { ProbeHost() }
        waitForIdle()
        assertNull(probe)
        assertEquals(0, built, "a view model built while signed out loads with no credentials")

        session.open("frodo.dotyou.cloud")
        waitForIdle()
        assertEquals("frodo.dotyou.cloud", assertNotNull(probe).identityAtInit)
        assertEquals(1, built)
    }

    @Test
    fun `signing out clears the identity's view models`() = runComposeUiTest {
        session.open("frodo.dotyou.cloud")
        setContent { ProbeHost() }
        waitForIdle()
        val first = assertNotNull(probe)

        session.close()
        waitForIdle()
        assertTrue(first.cleared)
        assertNull(probe)
    }

    @Test
    fun `an identity switch builds a fresh view model and clears the old one`() = runComposeUiTest {
        session.open("frodo.dotyou.cloud")
        setContent { ProbeHost() }
        waitForIdle()
        val frodo = assertNotNull(probe)

        session.open("sam.dotyou.cloud")
        waitForIdle()
        val sam = assertNotNull(probe)
        assertNotSame(frodo, sam)
        assertTrue(frodo.cleared)
        assertEquals("sam.dotyou.cloud", sam.identityAtInit)
    }

    @Test
    fun `leaving the composition keeps the view model, as an Android configuration change does`() = runComposeUiTest {
        session.open("frodo.dotyou.cloud")
        setContent { ProbeHost() }
        waitForIdle()
        val first = assertNotNull(probe)

        shown.value = false
        waitForIdle()
        shown.value = true
        waitForIdle()
        assertSame(first, probe)
        assertFalse(first.cleared)
        assertEquals(1, built)
    }
}
