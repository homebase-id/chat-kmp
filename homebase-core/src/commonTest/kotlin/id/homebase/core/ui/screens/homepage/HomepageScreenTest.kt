package id.homebase.core.ui.screens.homepage

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

@OptIn(ExperimentalTestApi::class)
class HomepageScreenTest {
    private var saving: suspend () -> Unit = {}
    private val store = object : HomepageStore {
        var settings = HomepageSettings(layout = HomepageLayout.Vertical)
        override suspend fun load() = HomepageTheme(null, newThemeAttribute(), settings)
        override suspend fun save(theme: HomepageTheme, to: HomepageSettings) = true.also { saving(); settings = to }
    }
    private val fired = mutableListOf<String>()

    private fun ComposeUiTest.show() {
        val model = HomepageViewModel(store, CoroutineScope(Dispatchers.Unconfined))
        runOnUiThread { model.open() }
        setContent {
            MaterialTheme { HomepageScreen(model, onOpenSite = { fired += "site" }, onLeave = {}) }
        }
        waitUntil { onAllNodesWithTag("homepage_open_site").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun ComposeUiTest.tap(tag: String) {
        onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }

    private fun ComposeUiTest.shown() = listOf("homepage_photo", "homepage_tabs", "homepage_headline")
        .filter { onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun eachLayoutShowsItsOwnSettings() = runComposeUiTest {
        show()
        val expected = mapOf(
            HomepageLayout.Vertical to listOf("homepage_photo", "homepage_tabs"),
            HomepageLayout.Horizontal to listOf("homepage_photo", "homepage_tabs"),
            HomepageLayout.Cover to listOf("homepage_headline"),
            HomepageLayout.Links to listOf("homepage_photo"),
            HomepageLayout.Off to emptyList(),
        )
        for ((layout, settings) in expected) {
            tap("homepage_layout_${layout.name}")
            onNodeWithTag("homepage_layout_${layout.name}").assertIsSelected()
            assertEquals(settings, shown(), layout.name)
        }
    }

    @Test
    fun saveWaitsForAChangeAndSendsIt() = runComposeUiTest {
        show()
        onNodeWithTag("homepage_save").assertIsNotEnabled()
        tap("homepage_layout_Links")
        onNodeWithTag("homepage_save").assertIsEnabled()
        tap("homepage_save")
        assertEquals(HomepageLayout.Links, store.settings.layout)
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
        show()
        tap("homepage_layout_Cover")
        tap("homepage_save")
        tap("homepage_colours")
        listOf("homepage_layout_Links", "homepage_headline", "homepage_colours_custom").forEach { onNodeWithTag(it).assertIsNotEnabled() }
        answer.complete(Unit)
        waitForIdle()
        onNodeWithTag("homepage_layout_Links").assertIsEnabled()
    }

    @Test
    fun aMessageShowsAboveAnOpenSheet() = runComposeUiTest {
        val answer = CompletableDeferred<Unit>()
        saving = { answer.await(); error("refused") }
        show()
        tap("homepage_layout_Cover")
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
