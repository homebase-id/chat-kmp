package id.homebase.core.util

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class StayAtTopTest {
    private val rows = (1..40).map { "Row $it" }

    private fun landsOnTop(state: LazyListState, check: ComposeUiTest.() -> Unit) =
        runDesktopComposeUiTest(width = 300, height = 400) {
            var shown by mutableStateOf(rows)
            setContent {
                StayAtTop(state, firstRow = shown.firstOrNull())
                LazyColumn(state = state) {
                    items(shown, key = { it }) { Text(it, Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
            runOnIdle { shown = listOf("New") + rows }
            waitForIdle()
            check()
        }

    @Test
    fun a_row_that_lands_on_top_shows_when_the_list_is_at_its_top() = landsOnTop(LazyListState()) {
        onNodeWithText("New").assertIsDisplayed()
    }

    @Test
    fun a_row_that_landed_while_the_list_was_away_leaves_it_where_it_was() = runDesktopComposeUiTest(width = 300, height = 400) {
        val state = LazyListState()
        var shown by mutableStateOf(rows)
        var away by mutableStateOf(false)
        setContent {
            if (!away) {
                StayAtTop(state, firstRow = shown.firstOrNull())
                LazyColumn(state = state) {
                    items(shown, key = { it }) { Text(it, Modifier.fillMaxWidth().height(48.dp)) }
                }
            }
        }
        runOnIdle { away = true }
        runOnIdle { shown = listOf("New") + rows }
        runOnIdle { away = false }
        waitForIdle()
        assertEquals(1 to 0, state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset)
    }

    @Test
    fun a_scrolled_list_stays_where_it_is() {
        val state = LazyListState(firstVisibleItemIndex = 10, firstVisibleItemScrollOffset = 7)
        landsOnTop(state) {
            onNodeWithText("Row 11").assertIsDisplayed()
            assertEquals(11 to 7, state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset)
        }
    }

    @Test
    fun a_list_only_a_little_off_its_top_stays_where_it_is() {
        val state = LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 7)
        landsOnTop(state) { assertEquals(1 to 7, state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset) }
    }
}
