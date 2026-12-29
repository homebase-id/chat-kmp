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
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class CardViewerViewModelTest {

    private val owner = OdinId("frodo.dotyou.cloud")
    private val host = ProfileCardViewModelTest.FakeHost()
    private val payload = CardPayload(design = CardDesign.BOARD, data = CardData(odinId = owner.domainName))

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(
        isAnother: Boolean = false,
        posts: suspend (OdinId) -> List<CardPost> = { emptyList() },
        connected: Boolean = true,
        openChat: suspend (OdinId) -> Uuid = { Uuid.NIL },
        hasStandIn: Boolean? = false,
        load: suspend (OdinId) -> CardPayload,
    ) = CardViewerViewModel(owner, { PeerCard(load(it), isAnother) }, posts, { host }, flowOf(connected), openChat)
        .also { vm -> hasStandIn?.let(vm::start) }

    @Test
    fun theFetchedCardIsRenderedAndShownOnceThePageIsReady() = runTest {
        val vm = viewModel(hasStandIn = null) { payload }
        assertTrue(host.rendered.isEmpty())

        vm.start(hasStandIn = false)
        assertEquals(listOf(payload), host.rendered.toList())
        assertFalse(vm.uiState.value.shown)

        host.onPaintRequest = { host.emitted.tryEmit(CardEvent.Painted) }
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

        val opened = async(UnconfinedTestDispatcher(testScheduler)) { vm.openUrl.first() }
        vm.openInBrowser()
        assertEquals("https://frodo.dotyou.cloud/card", opened.await())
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
    fun aPageRetryReloadsThePageWithoutFetchingAgain() = runTest {
        var fetches = 0
        host.isLoaded.value = false
        val vm = viewModel { fetches++; payload }
        host.emitted.emit(CardEvent.Error("HTTP 502"))

        vm.retry()

        assertNull(vm.uiState.value.failure)
        assertEquals(1, host.reloads)
        assertEquals(1, fetches)
    }

    @Test
    fun retryAfterBothTheFetchAndThePageFailedReloadsThePageAndFetchesAgain() = runTest {
        var fail = true
        host.isLoaded.value = false
        val vm = viewModel { if (fail) throw NetworkException(UnknownHostException("frodo.dotyou.cloud")) else payload }
        host.emitted.emit(CardEvent.Error("HTTP 502"))
        assertIs<CardViewerFailure.Page>(vm.uiState.value.failure)
        fail = false

        vm.retry()

        assertNull(vm.uiState.value.failure)
        assertEquals(1, host.reloads)
        assertEquals(listOf(payload), host.rendered.toList())
    }

    @Test
    fun aLinkOnTheCardOpensInTheBrowser() = runTest {
        val vm = viewModel { payload }
        val opened = async(UnconfinedTestDispatcher(testScheduler)) { vm.openUrl.first() }

        host.emitted.emit(CardEvent.Link("https://example.com"))

        assertEquals("https://example.com", opened.await())
    }

    @Test
    fun aNonWebLinkIsNotOpened() = runTest {
        val vm = viewModel { payload }
        val opened = mutableListOf<String>()
        val collecting = launch(UnconfinedTestDispatcher(testScheduler)) { vm.openUrl.collect { opened += it } }

        host.emitted.emit(CardEvent.Link("javascript:alert(1)"))

        assertTrue(opened.isEmpty())
        collecting.cancel()
    }

    @Test
    fun aCardOtherThanTheSentOneIsMarked() = runTest {
        assertTrue(viewModel(isAnother = true) { payload }.uiState.value.isAnotherCard)
        assertFalse(viewModel { payload }.uiState.value.isAnotherCard)
    }

    private val post = CardPost(id = "1", href = "https://frodo.dotyou.cloud/posts/public-posts/a", date = 1, type = "tweet")

    @Test
    fun theCardShowsBeforeItsPostsAndAgainWithThem() = runTest {
        val posts = CompletableDeferred<List<CardPost>>()
        viewModel(posts = { posts.await() }) { payload }
        assertEquals(listOf(payload), host.rendered.toList())

        posts.complete(listOf(post))

        assertEquals(listOf(payload, payload.copy(data = payload.data.copy(posts = listOf(post)))), host.rendered.toList())
    }

    @Test
    fun aCardThatHidesPostsNeverGetsThem() = runTest {
        val hiding = payload.copy(overrides = CardOverrides(fields = CardFields(hiddenSections = listOf(CARD_SECTION_POSTS))))
        viewModel(posts = { listOf(post) }) { hiding }

        assertEquals(listOf(hiding), host.rendered.toList())
    }

    @Test
    fun aFailedCardCanBeRetriedWhileItsPostsAreStillLoading() = runTest {
        var fail = true
        val vm = viewModel(posts = { withContext(NonCancellable) { awaitCancellation() } }) { if (fail) throw NetworkException(UnknownHostException("frodo.dotyou.cloud")) else payload }
        fail = false

        vm.retry()

        assertEquals(listOf(payload), host.rendered.toList())
    }

    @Test
    fun aPictureStandsInUntilTheCardHasItsPosts() = runTest {
        host.onPaintRequest = { host.emitted.tryEmit(CardEvent.Painted) }
        val posts = CompletableDeferred<List<CardPost>>()
        val vm = viewModel(posts = { posts.await() }, hasStandIn = true) { payload }
        host.emitted.emit(CardEvent.Ready("board", 10))
        assertFalse(vm.uiState.value.shown)

        posts.complete(emptyList())

        assertTrue(vm.uiState.value.shown)
    }

    @Test
    fun thePageSaysItsColourAndWhetherThereIsMoreBelow() = runTest {
        val vm = viewModel { payload }

        host.emitted.emit(CardEvent.Edges(topArgb = 0xFF102030.toInt(), bottomArgb = null))
        host.emitted.emit(CardEvent.Scrolled(atTop = true, more = true))

        assertEquals(0xFF102030.toInt(), vm.uiState.value.groundArgb)
        assertTrue(vm.uiState.value.hasMoreBelow)
    }

    @Test
    fun messagingIsForConnectionsAndStartsOnce() = runTest {
        assertFalse(viewModel(connected = false) { payload }.uiState.value.canMessage)
        val chat = CompletableDeferred<Uuid>()
        var opens = 0
        val vm = viewModel(openChat = { opens++; chat.await() }) { payload }
        val opened = async(UnconfinedTestDispatcher(testScheduler)) { vm.events.first() }
        assertTrue(vm.uiState.value.canMessage)

        vm.message()
        vm.message()
        chat.complete(Uuid.NIL)

        assertEquals(CardViewerEvent.OpenConversation(Uuid.NIL), opened.await())
        assertEquals(1, opens)
        assertFalse(vm.uiState.value.isOpeningChat)
    }

    @Test
    fun aChatThatCannotOpenSaysSo() = runTest {
        val vm = viewModel(openChat = { error("no chat") }) { payload }
        val event = async(UnconfinedTestDispatcher(testScheduler)) { vm.events.first() }

        vm.message()

        assertEquals(CardViewerEvent.ChatFailed, event.await())
        assertFalse(vm.uiState.value.isOpeningChat)
    }
}
