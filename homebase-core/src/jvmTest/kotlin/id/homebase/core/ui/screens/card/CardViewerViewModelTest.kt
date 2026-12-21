package id.homebase.core.ui.screens.card

import id.homebase.api.client.FailureKind
import id.homebase.api.client.NetworkException
import id.homebase.api.common.OdinId
import java.net.UnknownHostException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class CardViewerViewModelTest {

    private val owner = OdinId("frodo.dotyou.cloud")
    private val host = ProfileCardViewModelTest.FakeHost()
    private val payload = CardPayload(design = CardDesign.BOARD, data = CardData(odinId = owner.domainName))

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(load: suspend (OdinId) -> CardPayload) = CardViewerViewModel(owner, load, { host })

    @Test
    fun theFetchedCardIsRenderedAndShownOnceThePageIsReady() = runTest {
        val vm = viewModel { payload }
        assertEquals(listOf(payload), host.rendered.toList())
        assertFalse(vm.uiState.value.shown)

        host.emitted.emit(CardEvent.Ready("board", 10))

        assertTrue(vm.uiState.value.shown)
        assertNull(vm.uiState.value.failure)
    }

    @Test
    fun aFailedFetchSaysWhyAndOffersTheBrowser() = runTest {
        val vm = viewModel { throw NetworkException(UnknownHostException("frodo.dotyou.cloud")) }

        val failure = assertIs<CardViewerFailure.Fetch>(vm.uiState.value.failure)
        assertEquals(FailureKind.Network, failure.kind)
        assertTrue(host.rendered.isEmpty())

        val opened = async(UnconfinedTestDispatcher(testScheduler)) { vm.events.first() }
        vm.openInBrowser()
        assertEquals(CardViewerEvent.OpenUrl("https://frodo.dotyou.cloud/card"), opened.await())
    }

    @Test
    fun retryFetchesAgain() = runTest {
        var fail = true
        val vm = viewModel { if (fail) throw NetworkException(UnknownHostException("frodo.dotyou.cloud")) else payload }
        fail = false

        vm.retry()

        assertNull(vm.uiState.value.failure)
        assertEquals(listOf(payload), host.rendered.toList())
    }

    @Test
    fun aServerWithoutTheCardPageFallsBackToTheBrowser() = runTest {
        host.isLoaded.value = false
        val vm = viewModel { payload }

        host.emitted.emit(CardEvent.Error("no loaded event", unsupported = true))

        assertEquals(CardViewerFailure.Page(unsupported = true), vm.uiState.value.failure)
    }

    @Test
    fun aLinkOnTheCardOpensInTheBrowser() = runTest {
        val vm = viewModel { payload }
        val opened = async(UnconfinedTestDispatcher(testScheduler)) { vm.events.first() }

        host.emitted.emit(CardEvent.Link("https://example.com"))

        assertEquals(CardViewerEvent.OpenUrl("https://example.com"), opened.await())
    }
}
