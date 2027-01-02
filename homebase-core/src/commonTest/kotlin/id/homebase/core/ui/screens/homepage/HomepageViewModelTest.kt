package id.homebase.core.ui.screens.homepage

import id.homebase.core.util.FailureReason
import id.homebase.resources.MR
import id.homebase.resources.homepage_image_unreadable
import id.homebase.resources.homepage_site_unusable
import id.homebase.resources.homepage_sites_unreadable
import id.homebase.resources.homepage_templates_none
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
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

@OptIn(ExperimentalCoroutinesApi::class)
class HomepageViewModelTest {
    private class FakeStore : HomepageStore {
        var settings = HomepageSettings(choice = HomepageChoice.Template("posts"), favicon = emoji("Hello"))
        var loads = 0
        var loadError: Exception? = null
        var beforeLoad: suspend () -> Unit = {}
        var save: suspend (HomepageSettings) -> HomepageSaveResult = { settings = it; HomepageSaveResult.Saved }
        var cleaned = 0
        var clean: suspend () -> Boolean = { true }
        var saved: HomepageTemplate? = null
        var lists = 0
        var list: suspend () -> List<HomepageTemplate> = { listOf(POSTS, LINKS) }

        override suspend fun templates(): List<HomepageTemplate> {
            lists++
            return list()
        }

        override suspend fun load(): HomepageTheme {
            loads++
            beforeLoad()
            loadError?.let { throw it }
            return HomepageTheme(null, newThemeAttribute(), settings)
        }

        override suspend fun save(theme: HomepageTheme, to: HomepageSettings, template: HomepageTemplate?): HomepageSaveResult {
            saved = template
            return save(to)
        }

        override suspend fun deleteFormerPage(theme: HomepageTheme): Boolean {
            cleaned++
            return clean()
        }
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
        model.edit { it.copy(favicon = emoji("Hi")) }
        model.open()
        assertEquals(emoji("Hi"), model.uiState.value.edited.favicon)
        assertEquals(1, store.loads)
    }

    @Test
    fun savingIsOfferedOnlyForAChange() {
        val model = viewModel()
        assertFalse(model.uiState.value.canSave)
        model.edit { it.copy(favicon = emoji("Hi")) }
        assertTrue(model.uiState.value.canSave)
        model.edit { it.copy(favicon = emoji("Hello")) }
        assertFalse(model.uiState.value.canSave)
    }

    @Test
    fun aSaveReadsTheHomePageAgain() {
        val model = viewModel()
        model.edit { it.copy(favicon = emoji("Hi")) }
        model.save()
        assertEquals(2, store.loads)
        val state = model.uiState.value
        assertEquals(HomepageUiState(theme = state.theme, edited = store.settings, templates = listOf(POSTS, LINKS)), state)
        assertEquals(store.settings, state.stored)
        assertEquals(emoji("Hi"), store.settings.favicon)
    }

    @Test
    fun aRefusedSaveKeepsTheEditsUntilTheReload() {
        val model = viewModel()
        store.save = { HomepageSaveResult.ChangedElsewhere }
        model.edit { it.copy(choice = LINKS_CHOSEN, favicon = emoji("Hi")) }
        model.save()
        assertTrue(model.uiState.value.changedElsewhere)
        assertEquals(LINKS_CHOSEN, model.uiState.value.edited.choice)
        assertEquals(emoji("Hi"), model.uiState.value.edited.favicon)
        store.settings = store.settings.copy(favicon = emoji("Theirs"))
        model.reload()
        assertEquals(emoji("Theirs"), model.uiState.value.edited.favicon)
        assertFalse(model.uiState.value.changedElsewhere)
    }

    @Test
    fun aFailedSaveKeepsTheEditsAndCanBeTriedAgain() {
        val model = viewModel()
        store.save = { throw IllegalStateException("full") }
        model.edit { it.copy(choice = LINKS_CHOSEN, favicon = emoji("Hi")) }
        model.save()
        assertEquals(LINKS_CHOSEN, model.uiState.value.edited.choice)
        assertEquals(emoji("Hi"), model.uiState.value.edited.favicon)
        assertTrue(model.uiState.value.canSave)
    }

    @Test
    fun whileASaveRunsNothingChangesAndNoSecondOneStarts() {
        val model = viewModel()
        val answer = CompletableDeferred<HomepageSaveResult>()
        var saves = 0
        store.save = { saves++; answer.await() }
        model.edit { it.copy(favicon = emoji("Hi")) }
        model.save()
        model.save()
        model.edit { it.copy(favicon = emoji("Later")) }
        assertEquals(1, saves)
        assertTrue(model.uiState.value.saving)
        assertEquals(emoji("Hi"), model.uiState.value.edited.favicon)
        answer.complete(HomepageSaveResult.Saved)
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
        assertEquals(emoji("Hello"), model.uiState.value.edited.favicon)
        assertEquals(1, store.lists, "the list was there")
    }

    @Test
    fun saveWaitsForAPickedImage() {
        val model = viewModel()
        val file = CompletableDeferred<HomepageImage.Picked>()
        model.edit { it.copy(favicon = emoji("Hi")) }
        model.picked({ file.await() }) { settings, image -> settings.copy(photo = image) }
        assertFalse(model.uiState.value.canSave)
        val image = HomepageImage.Picked(byteArrayOf(1))
        file.complete(image)
        assertTrue(model.uiState.value.canSave)
        assertEquals(image, model.uiState.value.edited.photo)
        assertEquals(emoji("Hi"), model.uiState.value.edited.favicon)
    }

    @Test
    fun aSaveThatFailsAwayFromTheScreenIsToldOnTheReturn() = runTest {
        val model = viewModel()
        model.edit { it.copy(favicon = emoji("Hi")) }
        val said = mapOf(UnreadableImage(PHOTO_PAYLOAD_KEY) to MR.string.homepage_image_unreadable, UnusableSite("links") to MR.string.homepage_site_unusable, UnreadableSites() to MR.string.homepage_sites_unreadable)
        for ((failure, text) in said) {
            store.save = { throw failure }
            model.save()
            assertEquals(HomepageUiEvent.SaveFailed(FailureReason.Known(text)), model.events.first())
        }
    }

    @Test
    fun aReturnWithoutEditsShowsWhatChangedMeanwhile() {
        val model = viewModel()
        store.settings = store.settings.copy(favicon = emoji("Theirs"))
        model.open()
        assertEquals(emoji("Theirs"), model.uiState.value.edited.favicon)
        store.loadError = IllegalStateException("offline")
        model.open()
        assertEquals(emoji("Theirs"), model.uiState.value.edited.favicon)
        assertNull(model.uiState.value.loadFailure)
    }

    @Test
    fun anEditMadeWhileTheReturnReadsIsKept() {
        val model = viewModel()
        val answer = CompletableDeferred<Unit>()
        store.beforeLoad = { answer.await() }
        model.open()
        model.edit { it.copy(favicon = emoji("Hi")) }
        answer.complete(Unit)
        assertEquals(emoji("Hi"), model.uiState.value.edited.favicon)
        assertTrue(model.uiState.value.canSave)
    }

    @Test
    fun discardedEditsAreGoneOnTheReturn() {
        val model = viewModel()
        model.edit { it.copy(favicon = emoji("Hi")) }
        model.discard()
        assertFalse(model.uiState.value.hasChanges)
        assertEquals(emoji("Hello"), model.uiState.value.edited.favicon)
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
        val answer = CompletableDeferred<HomepageSaveResult>()
        store.save = { answer.await() }
        model.edit { it.copy(favicon = emoji("Hi")) }
        model.save()
        slowRead.completeExceptionally(IllegalStateException("offline"))
        assertTrue(model.uiState.value.saving)
        assertNull(model.uiState.value.loadFailure)
        answer.completeExceptionally(IllegalStateException("offline"))
        assertEquals(emoji("Hi"), model.uiState.value.edited.favicon)
        assertTrue(model.uiState.value.canSave)
    }

    @Test
    fun aReloadAsksAgainWhileAnOlderReadStillRuns() {
        val model = viewModel()
        store.beforeLoad = { awaitCancellation() }
        model.open()
        store.beforeLoad = {}
        store.settings = store.settings.copy(favicon = emoji("Theirs"))
        model.reload()
        assertEquals(3, store.loads)
        assertEquals(emoji("Theirs"), model.uiState.value.edited.favicon)
    }

    @Test
    fun aSaveSendsTheTemplateThatIsChosen() {
        val model = viewModel()
        model.edit { it.copy(choice = LINKS_CHOSEN) }
        assertEquals(LINKS, model.uiState.value.chosenTemplate)
        model.save()
        assertEquals(LINKS, store.saved)
        model.edit { it.copy(choice = HomepageChoice.Off) }
        assertNull(model.uiState.value.chosenTemplate)
        model.save()
        assertNull(store.saved)
    }

    @Test
    fun aListThatCannotBeLoadedLeavesTheRestAndCanBeTriedAgain() {
        store.list = { throw NoTemplates() }
        val model = viewModel()
        assertEquals(FailureReason.Known(MR.string.homepage_templates_none), model.uiState.value.templatesFailure)
        model.edit { it.copy(favicon = emoji("Hi")) }
        model.save()
        assertEquals(emoji("Hi"), store.settings.favicon)
        assertNotNull(model.uiState.value.templatesFailure)
        model.edit { it.copy(choice = HomepageChoice.Off) }
        store.list = { listOf(POSTS) }
        model.loadTemplates()
        assertEquals(listOf(POSTS), model.uiState.value.templates)
        assertNull(model.uiState.value.templatesFailure)
        assertEquals(HomepageChoice.Off, model.uiState.value.edited.choice)
    }

    @Test
    fun aReturnListsAgainButNeverTakesAwayWhatIsChosen() {
        val model = viewModel()
        store.list = { throw IllegalStateException("offline") }
        model.open()
        assertEquals(listOf(POSTS, LINKS), model.uiState.value.templates)
        assertNull(model.uiState.value.templatesFailure)
        model.edit { it.copy(choice = LINKS_CHOSEN) }
        store.list = { listOf(POSTS) }
        model.open()
        assertEquals(LINKS, model.uiState.value.chosenTemplate)
        assertEquals(2, store.lists)
        model.discard()
        model.open()
        assertEquals(listOf(POSTS), model.uiState.value.templates)
        assertEquals(3, store.lists)
    }

    @Test
    fun aHomepageThatIsNotOfferedIsToldApart() {
        fun isNotOffered(choice: HomepageChoice): Boolean {
            store.settings = store.settings.copy(choice = choice)
            return viewModel().uiState.value.isNotOffered
        }
        assertFalse(isNotOffered(HomepageChoice.Template("posts")))
        assertFalse(isNotOffered(HomepageChoice.Off))
        assertTrue(isNotOffered(HomepageChoice.Other))
        assertTrue(isNotOffered(HomepageChoice.Template("business")))
        store.list = { throw NoTemplates() }
        assertTrue(isNotOffered(HomepageChoice.Template("posts")))
        store.list = { throw NoTemplates() }
        val model = viewModel()
        store.list = { awaitCancellation() }
        model.loadTemplates()
        assertTrue(model.uiState.value.listing)
        assertTrue(model.uiState.value.isNotOffered, "not gone while the list is asked for again")
        assertFalse(isNotOffered(HomepageChoice.Template("business")), "not before the list is there")
    }

    @Test
    fun openingCleansUpOnceTheSettingsAreReadWithoutHoldingUpTheScreen() = runTest {
        val cleaning = CompletableDeferred<Boolean>()
        store.clean = { cleaning.await() }
        store.loadError = IllegalStateException("offline")
        val model = viewModel()
        assertEquals(0, store.cleaned)
        store.loadError = null
        model.open()
        assertEquals(1, store.cleaned)
        assertNotNull(model.uiState.value.stored)
        model.edit { it.copy(favicon = emoji("Hi")) }
        assertTrue(model.uiState.value.canSave)
        model.discard()
        model.open()
        assertEquals(1, store.cleaned, "one at a time")
        cleaning.complete(false)
        assertEquals(HomepageUiEvent.FormerPageLeft, model.events.first())
        model.edit { it.copy(favicon = emoji("Hi")) }
        model.save()
        assertEquals(1, store.cleaned, "not after the read that follows a save")
    }

    @Test
    fun aSaveThatLeavesAFormerPageIsStillSaved() = runTest {
        val model = viewModel()
        store.save = { store.settings = it; HomepageSaveResult.FormerPageLeft }
        model.edit { it.copy(favicon = emoji("Hi")) }
        model.save()
        assertEquals(listOf(HomepageUiEvent.Saved, HomepageUiEvent.FormerPageLeft), model.events.take(2).toList())
        assertFalse(model.uiState.value.hasChanges)
    }

    @Test
    fun aSaveThatFailedButMayHaveLandedSaysBoth() = runTest {
        val model = viewModel()
        store.save = { throw FormerPageMayBeLeft(UnusableSite("links")) }
        model.edit { it.copy(favicon = emoji("Hi")) }
        model.save()
        val failed = HomepageUiEvent.SaveFailed(FailureReason.Known(MR.string.homepage_site_unusable))
        assertEquals(listOf(failed, HomepageUiEvent.FormerPageLeft), model.events.take(2).toList())
        assertTrue(model.uiState.value.canSave)
    }

    private companion object {
        val POSTS = homepageTemplate("posts")
        val LINKS = homepageTemplate("links")
        val LINKS_CHOSEN = HomepageChoice.Template("links")

        fun emoji(text: String) = HomepageFavicon.Emoji(text)
    }
}

internal fun homepageTemplate(id: String) =
    HomepageTemplate(id, id.replaceFirstChar(Char::uppercase), "", coverPhoto = id == "posts", JsonObject(mapOf("pages" to JsonArray(listOf(JsonObject(emptyMap()))))))
