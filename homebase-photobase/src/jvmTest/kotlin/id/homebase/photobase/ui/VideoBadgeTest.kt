package id.homebase.photobase.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class VideoBadgeTest {

    private fun lengths(tile: Dp, durationMs: Long?, text: String): Int {
        var shown = -1
        runComposeUiTest {
            setContent { MaterialTheme { Box(Modifier.width(tile)) { VideoBadge(durationMs) } } }
            onNodeWithTag(VideoBadgeTag, useUnmergedTree = true).assertWidthIsEqualTo(tile)
            shown = onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().count { it.layoutInfo.isPlaced }
        }
        return shown
    }

    @Test
    fun aTileShowsItsVideosLengthBesideThePlayIcon() {
        assertEquals(1, lengths(120.dp, 83_000, "1:23"))
        assertEquals(1, lengths(120.dp, 11_400, "0:11"))
        assertEquals(1, lengths(120.dp, 3_723_000, "1:02:03"))
    }

    @Test
    fun aTileTooNarrowForTheLengthKeepsOnlyThePlayIcon() {
        assertEquals(0, lengths(40.dp, 83_000, "1:23"))
    }
}
