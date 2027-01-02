package id.homebase.core.ui.screens.homepage

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

@OptIn(ExperimentalTestApi::class, DelicateCoilApi::class)
class HomepageScreenTest {
    // The pictures make Coil's singleton, and an app start in a later test must find none.
    @AfterTest
    fun cleanUp() = SingletonImageLoader.reset()

    private var saving: suspend () -> Unit = {}
    private val store = object : HomepageStore {
        var settings = HomepageSettings(choice = HomepageChoice.Template("posts"))
        var siteName: String? = null
        var list: suspend () -> List<HomepageTemplate> = { listOf(homepageTemplate("posts"), homepageTemplate("links")) }
        override suspend fun templates() = list()
        var attribute = newThemeAttribute()
        override suspend fun load() = HomepageTheme(null, attribute, settings, siteName)
        override suspend fun save(theme: HomepageTheme, to: HomepageSettings, template: HomepageTemplate?) = HomepageSaveResult.Saved.also { saving(); settings = to }
        var clean = true
        override suspend fun deleteFormerPage(theme: HomepageTheme) = clean
    }
    private val fired = mutableListOf<String>()

    private fun ComposeUiTest.show(width: Dp = Dp.Unspecified) {
        val model = HomepageViewModel(store, CoroutineScope(Dispatchers.Unconfined))
        runOnUiThread { model.open() }
        setContent {
            MaterialTheme {
                Box(Modifier.width(width)) { HomepageScreen(model, onOpenSite = { fired += "site" }, onPreview = { fired += it.id }, onLeave = {}) }
            }
        }
        waitUntil { onAllNodesWithTag("homepage_open_site").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun ComposeUiTest.tap(tag: String) {
        onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    private fun ComposeUiTest.isShown(tag: String) = onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theTemplatesAndOffCanBeChosenAndOneChosenCanBePreviewed() = runComposeUiTest {
        show()
        onNodeWithTag("homepage_template_posts").assertIsSelected()
        assertFalse(isShown("homepage_now"))
        tap("homepage_template_links")
        onNodeWithTag("homepage_template_links").assertIsSelected()
        onNodeWithTag("homepage_template_posts").assertIsNotSelected()
        onNodeWithText("Preview Links").assertExists()
        tap("homepage_preview")
        assertEquals(listOf("links"), fired)
        assertEquals(HomepageChoice.Template("posts"), store.settings.choice)
        tap("homepage_off")
        onNodeWithTag("homepage_off").assertIsSelected()
        assertFalse(isShown("homepage_preview"))
        listOf("homepage_colours", "homepage_favicon").forEach { onNodeWithTag(it).assertExists() }
    }

    @Test
    fun theCoverPhotoIsOfferedWhereItShowsAndStaysStoredElsewhere() = runComposeUiTest {
        val photo = HomepageImage.Stored("headr_key", null)
        store.settings = store.settings.copy(photo = photo)
        show()
        val row = onNodeWithTag("homepage_photo").getUnclippedBoundsInRoot()
        assertTrue(onNodeWithTag("homepage_photo_remove").getUnclippedBoundsInRoot().top >= row.bottom)
        tap("homepage_template_links")
        assertFalse(isShown("homepage_photo"))
        assertFalse(isShown("homepage_photo_remove"))
        tap("homepage_save")
        assertEquals(photo, store.settings.photo)
        tap("homepage_off")
        assertFalse(isShown("homepage_photo"))
        tap("homepage_template_posts")
        onNodeWithTag("homepage_photo_remove").assertExists()
    }

    @Test
    fun anOldLayoutOffersTheCoverPhoto() = runComposeUiTest {
        store.settings = HomepageSettings(choice = HomepageChoice.Other)
        show()
        onNodeWithTag("homepage_photo").assertExists()
    }

    @Test
    fun aFreePageOffersNoCoverPhoto() = runComposeUiTest {
        store.settings = HomepageSettings(choice = HomepageChoice.Other)
        store.attribute = Json.parseToJsonElement("""{"data":{"site":{"kind":"page","fileId":"x"}}}""").jsonObject
        show()
        assertFalse(isShown("homepage_photo"))
        onNodeWithTag("homepage_colours").assertExists()
        tap("homepage_template_posts")
        onNodeWithTag("homepage_photo").assertExists()
    }

    @Test
    fun theCoverPhotoWaitsForTheListAndStaysWhenThereIsNone() = runComposeUiTest {
        val answer = CompletableDeferred<List<HomepageTemplate>>()
        store.list = { answer.await() }
        show()
        assertFalse(isShown("homepage_photo"))
        answer.completeExceptionally(NoTemplates())
        waitUntil { isShown("homepage_photo") }
    }

    private fun ComposeUiTest.assertTemplatesPerRow(expected: Int, width: Dp) {
        val ids = listOf("posts", "channels", "profile", "links")
        store.list = { ids.map(::homepageTemplate) }
        show(width)
        val bounds = ids.map { onNodeWithTag("homepage_template_$it").getUnclippedBoundsInRoot() }
        assertEquals(expected, bounds.count { it.top == bounds.first().top })
        assertTrue(bounds.all { it.left >= 0.dp && it.right <= width }, "$bounds")
    }

    @Test
    fun aPhoneShowsTwoTemplatesInARow() = runComposeUiTest { assertTemplatesPerRow(2, 360.dp) }

    @Test
    fun aWideWindowShowsThemAllInOne() = runComposeUiTest { assertTemplatesPerRow(4, 900.dp) }

    @Test
    fun anotherPageIsTheOneChosenUntilATemplateIsSaved() = runComposeUiTest {
        store.settings = HomepageSettings(choice = HomepageChoice.Other)
        store.siteName = "My own page"
        show()
        onNodeWithTag("homepage_now").assertIsSelected()
        onNodeWithText("My own page", useUnmergedTree = true).assertExists()
        assertFalse(isShown("homepage_preview"))
        onNodeWithTag("homepage_save").assertIsNotEnabled()
        tap("homepage_template_posts")
        onNodeWithTag("homepage_now").assertIsNotSelected()
        tap("homepage_now")
        onNodeWithTag("homepage_save").assertIsNotEnabled()
        tap("homepage_template_posts")
        tap("homepage_save")
        onNodeWithTag("homepage_template_posts").assertIsSelected()
        assertFalse(isShown("homepage_now"))
    }

    @Test
    fun theClosingRowOfAnotherPageCannotBeChosen() = runComposeUiTest {
        store.settings = HomepageSettings(choice = HomepageChoice.Other)
        show()
        tap("homepage_template_posts")
        mainClock.autoAdvance = false
        onNodeWithTag("homepage_save").performSemanticsAction(SemanticsActions.OnClick)
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        onNodeWithTag("homepage_now").assertIsNotEnabled()
    }

    @Test
    fun aFormerPageThatIsLeftIsTold() = runComposeUiTest {
        store.clean = false
        show()
        waitUntil { onAllNodes(hasText("may still be open to anyone", substring = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aListThatCannotBeLoadedSaysSoAndTheRestWorks() = runComposeUiTest {
        val loaded = store.list
        store.list = { throw NoTemplates() }
        show()
        onNodeWithText("Couldn't load the pages to choose from", substring = true).assertExists()
        onNodeWithTag("homepage_now").assertIsSelected()
        tap("homepage_off")
        tap("homepage_save")
        assertEquals(HomepageChoice.Off, store.settings.choice)
        store.list = loaded
        tap("homepage_templates_retry")
        onNodeWithTag("homepage_template_posts").assertIsEnabled()
        assertFalse(isShown("homepage_templates_retry"))
    }

    @Test
    fun saveWaitsForAChangeAndSendsIt() = runComposeUiTest {
        show()
        onNodeWithTag("homepage_save").assertIsNotEnabled()
        tap("homepage_template_links")
        onNodeWithTag("homepage_save").assertIsEnabled()
        tap("homepage_save")
        assertEquals(HomepageChoice.Template("links"), store.settings.choice)
    }

    @Test
    fun theSiteOpens() = runComposeUiTest {
        show()
        tap("homepage_open_site")
        assertEquals(listOf("site"), fired)
    }

    @Test
    fun nothingCanBeChangedWhileASaveRuns() = runComposeUiTest {
        val answer = CompletableDeferred<Unit>()
        saving = { answer.await() }
        store.settings = HomepageSettings(choice = HomepageChoice.Template("links"))
        show()
        tap("homepage_template_posts")
        tap("homepage_save")
        tap("homepage_colours")
        listOf("homepage_template_links", "homepage_off", "homepage_photo", "homepage_colours_custom").forEach { onNodeWithTag(it).assertIsNotEnabled() }
        answer.complete(Unit)
        waitForIdle()
        onNodeWithTag("homepage_template_links").assertIsEnabled()
    }

    @Test
    fun aMessageShowsAboveAnOpenSheet() = runComposeUiTest {
        val answer = CompletableDeferred<Unit>()
        saving = { answer.await(); error("refused") }
        show()
        tap("homepage_template_links")
        tap("homepage_save")
        tap("homepage_colours")
        answer.complete(Unit)
        waitUntil { onAllNodes(hasText("Couldn't save", substring = true) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aColourPickerOpenedAtTheEndScrollsIntoView() = runComposeUiTest {
        show()
        tap("homepage_colours")
        tap("homepage_colours_custom")
        onNodeWithText("Dark: Button text").performScrollTo().performClick()
        waitForIdle()
        val picker = onNodeWithTag("homepage_colour_picker")
        val whole = picker.getUnclippedBoundsInRoot()
        val seen = picker.getBoundsInRoot()
        assertEquals((whole.bottom - whole.top).value, (seen.bottom - seen.top).value, 1f)
    }

    @Test
    fun aPresetIsNotEditedWhileTheCustomRowsClose() = runComposeUiTest {
        show()
        tap("homepage_colours")
        tap("homepage_colours_custom")
        mainClock.autoAdvance = false
        onNodeWithText(PinkColours.name).performSemanticsAction(SemanticsActions.OnClick)
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        onNodeWithText("Dark: Button text").assertIsNotEnabled()
    }
}
