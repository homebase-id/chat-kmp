package id.homebase.core.ui.screens.homepage

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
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

    private fun ComposeUiTest.show(onOpenCard: (() -> Unit)? = { fired += "card" }) {
        val model = HomepageViewModel(store, CoroutineScope(Dispatchers.Unconfined))
        runOnUiThread { model.open() }
        setContent {
            MaterialTheme { HomepageScreen(model, onOpenSite = { fired += "site" }, onOpenCard = onOpenCard, onLeave = {}) }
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
    fun theSiteAndTheCardOpen() = runComposeUiTest {
        show()
        tap("homepage_open_site")
        tap("homepage_card")
        assertEquals(listOf("site", "card"), fired)
    }

    @Test
    fun theCardHasNoRowWhileItsSwitchIsOff() = runComposeUiTest {
        show(onOpenCard = null)
        onNodeWithTag("homepage_card").assertDoesNotExist()
    }

    @Test
    fun nothingCanBeChangedWhileASaveRuns() = runComposeUiTest {
        val answer = CompletableDeferred<Unit>()
        saving = { answer.await() }
        show()
        tap("homepage_layout_Cover")
        tap("homepage_save")
        listOf("homepage_layout_Links", "homepage_headline", "homepage_colours_custom").forEach { onNodeWithTag(it).assertIsNotEnabled() }
        answer.complete(Unit)
        waitForIdle()
        onNodeWithTag("homepage_layout_Links").assertIsEnabled()
    }
}
