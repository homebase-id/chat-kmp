package id.homebase.core.ui.screens.homepage

import id.homebase.core.util.FailureReason
import id.homebase.resources.MR
import id.homebase.resources.homepage_image_unreadable
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class HomepageViewModelTest {
    private class FakeStore : HomepageStore {
        var settings = HomepageSettings(layout = HomepageLayout.Vertical, headline = "Hello")
        var loads = 0
        var loadError: Exception? = null
        var beforeLoad: suspend () -> Unit = {}
        var save: suspend (HomepageSettings) -> Boolean = { settings = it; true }

        override suspend fun load(): HomepageTheme {
            loads++
            beforeLoad()
            loadError?.let { throw it }
            return HomepageTheme(null, newThemeAttribute(), settings)
        }

        override suspend fun save(theme: HomepageTheme, to: HomepageSettings) = save(to)
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val store = FakeStore()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() = HomepageViewModel(store, CoroutineScope(dispatcher)).also { it.open() }

    @Test
    fun aReturnToTheScreenKeepsTheEdits() {
        val model = viewModel()
        model.edit { it.copy(headline = "Hi") }
        model.open()
        assertEquals("Hi", model.uiState.value.edited.headline)
        assertEquals(1, store.loads)
    }

    @Test
    fun savingIsOfferedOnlyForAChange() {
        val model = viewModel()
        assertFalse(model.uiState.value.canSave)
        model.edit { it.copy(headline = "Hi") }
        assertTrue(model.uiState.value.canSave)
        model.edit { it.copy(headline = "Hello") }
        assertFalse(model.uiState.value.canSave)
    }

    @Test
    fun aSaveReadsTheHomePageAgain() {
        val model = viewModel()
        model.edit { it.copy(headline = "Hi") }
        model.save()
        assertEquals(2, store.loads)
        val state = model.uiState.value
        assertEquals(HomepageUiState(theme = state.theme, edited = store.settings), state)
        assertEquals(store.settings, state.stored)
        assertEquals("Hi", store.settings.headline)
    }

    @Test
    fun aRefusedSaveKeepsTheEditsUntilTheReload() {
        val model = viewModel()
        store.save = { false }
        model.edit { it.copy(headline = "Hi") }
        model.save()
        assertTrue(model.uiState.value.changedElsewhere)
        assertEquals("Hi", model.uiState.value.edited.headline)
        store.settings = store.settings.copy(headline = "Theirs")
        model.reload()
        assertEquals("Theirs", model.uiState.value.edited.headline)
        assertFalse(model.uiState.value.changedElsewhere)
    }

    @Test
    fun aFailedSaveKeepsTheEditsAndCanBeTriedAgain() {
        val model = viewModel()
        store.save = { throw IllegalStateException("full") }
        model.edit { it.copy(headline = "Hi") }
        model.save()
        assertEquals("Hi", model.uiState.value.edited.headline)
        assertTrue(model.uiState.value.canSave)
    }

    @Test
    fun whileASaveRunsNothingChangesAndNoSecondOneStarts() {
        val model = viewModel()
        val answer = CompletableDeferred<Boolean>()
        var saves = 0
        store.save = { saves++; answer.await() }
        model.edit { it.copy(headline = "Hi") }
        model.save()
        model.save()
        model.edit { it.copy(headline = "Later") }
        assertEquals(1, saves)
        assertTrue(model.uiState.value.saving)
        assertEquals("Hi", model.uiState.value.edited.headline)
        answer.complete(true)
        assertFalse(model.uiState.value.saving)
    }

    @Test
    fun aFailedLoadSaysWhyAndCanBeTriedAgain() {
        store.loadError = IllegalStateException("broken")
        val model = viewModel()
        assertNotNull(model.uiState.value.loadFailure)
        assertNull(model.uiState.value.stored)
        store.loadError = null
        model.open()
        assertNull(model.uiState.value.loadFailure)
        assertEquals("Hello", model.uiState.value.edited.headline)
    }

    @Test
    fun saveWaitsForAPickedImage() {
        val model = viewModel()
        val file = CompletableDeferred<HomepageImage.Picked>()
        model.edit { it.copy(headline = "Hi") }
        model.picked({ file.await() }) { settings, image -> settings.copy(photo = image) }
        assertFalse(model.uiState.value.canSave)
        val image = HomepageImage.Picked(byteArrayOf(1))
        file.complete(image)
        assertTrue(model.uiState.value.canSave)
        assertEquals(image, model.uiState.value.edited.photo)
        assertEquals("Hi", model.uiState.value.edited.headline)
    }

    @Test
    fun aSaveThatFailsAwayFromTheScreenIsToldOnTheReturn() = runTest {
        val model = viewModel()
        store.save = { throw UnreadableImage(PHOTO_PAYLOAD_KEY) }
        model.edit { it.copy(headline = "Hi") }
        model.save()
        assertEquals(HomepageUiEvent.SaveFailed(FailureReason.Known(MR.string.homepage_image_unreadable)), model.events.first())
    }

    @Test
    fun aReturnWithoutEditsShowsWhatChangedMeanwhile() {
        val model = viewModel()
        store.settings = store.settings.copy(headline = "Theirs")
        model.open()
        assertEquals("Theirs", model.uiState.value.edited.headline)
        store.loadError = IllegalStateException("offline")
        model.open()
        assertEquals("Theirs", model.uiState.value.edited.headline)
        assertNull(model.uiState.value.loadFailure)
    }

    @Test
    fun anEditMadeWhileTheReturnReadsIsKept() {
        val model = viewModel()
        val answer = CompletableDeferred<Unit>()
        store.beforeLoad = { answer.await() }
        model.open()
        model.edit { it.copy(headline = "Hi") }
        answer.complete(Unit)
        assertEquals("Hi", model.uiState.value.edited.headline)
        assertTrue(model.uiState.value.canSave)
    }

    @Test
    fun discardedEditsAreGoneOnTheReturn() {
        val model = viewModel()
        model.edit { it.copy(headline = "Hi") }
        model.discard()
        assertFalse(model.uiState.value.hasChanges)
        assertEquals("Hello", model.uiState.value.edited.headline)
    }

    @Test
    fun aDiscardedPickNeverComesBack() {
        val model = viewModel()
        val slow = CompletableDeferred<HomepageImage.Picked>()
        model.picked({ slow.await() }) { settings, image -> settings.copy(photo = image) }
        model.discard()
        assertFalse(model.uiState.value.isBusy)
        val next = CompletableDeferred<HomepageImage.Picked>()
        model.picked({ next.await() }) { settings, image -> settings.copy(photo = image) }
        slow.complete(HomepageImage.Picked(byteArrayOf(1)))
        assertTrue(model.uiState.value.picking)
        assertNull(model.uiState.value.edited.photo)
    }

    @Test
    fun aReadThatFailsDuringASaveKeepsTheEdits() {
        val model = viewModel()
        val slowRead = CompletableDeferred<Unit>()
        store.beforeLoad = { slowRead.await() }
        model.open()
        val answer = CompletableDeferred<Boolean>()
        store.save = { answer.await() }
        model.edit { it.copy(headline = "Hi") }
        model.save()
        slowRead.completeExceptionally(IllegalStateException("offline"))
        assertTrue(model.uiState.value.saving)
        assertNull(model.uiState.value.loadFailure)
        answer.completeExceptionally(IllegalStateException("offline"))
        assertEquals("Hi", model.uiState.value.edited.headline)
        assertTrue(model.uiState.value.canSave)
    }

    @Test
    fun aReloadAsksAgainWhileAnOlderReadStillRuns() {
        val model = viewModel()
        store.beforeLoad = { awaitCancellation() }
        model.open()
        store.beforeLoad = {}
        store.settings = store.settings.copy(headline = "Theirs")
        model.reload()
        assertEquals(3, store.loads)
        assertEquals("Theirs", model.uiState.value.edited.headline)
    }
}
