package id.homebase.photobase.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// 96 dp is the grid's narrowest tile; the app's theme, as its label size decides what fits.
@OptIn(ExperimentalTestApi::class)
class VideoBadgeTest {

    private fun ComposeUiTest.tile(fontScale: Float = 1f, badges: @Composable () -> Unit) = setContent {
        HomebaseTheme(darkTheme = true, followsSystemTheme = false) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                Column(Modifier.width(96.dp)) { badges() }
            }
        }
    }

    private fun ComposeUiTest.assertEveryIconShows(count: Int) {
        val icons = onAllNodesWithTag(VIDEO_BADGE_ICON_TAG, useUnmergedTree = true)
        assertEquals(count, icons.fetchSemanticsNodes().size)
        repeat(count) { icons[it].assertIsDisplayed() }
    }

    @Test
    fun aTileShowsItsVideosLengthBesideThePlayIcon() = runComposeUiTest {
        tile { VideoBadge(83_000) }
        val length = onNodeWithText("1:23", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        val icon = onNodeWithTag(VIDEO_BADGE_ICON_TAG, useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        assertTrue(length.right <= icon.left, "the length $length ends before the icon $icon")
        assertEquals(92.dp, icon.right)
        onNodeWithTag(VIDEO_BADGE_TAG, useUnmergedTree = true).assertWidthIsEqualTo(96.dp)
    }

    @Test
    fun lengthsReadAsMinutesAndSecondsWithHoursWhenNeededAndNeverZero() = runComposeUiTest {
        tile { listOf(800L, 11_400L, 3_723_000L).forEach { VideoBadge(it) } }
        listOf("0:01", "0:11", "1:02:03").forEach { onNodeWithText(it, useUnmergedTree = true).assertIsDisplayed() }
    }

    @Test
    fun aVideoOfUnknownLengthKeepsItsIcon() = runComposeUiTest {
        tile { Box { VideoBadge(null) } }
        assertEveryIconShows(1)
    }

    @Test
    fun atALargeFontALengthThatDoesNotFitIsDroppedNotClipped() = runComposeUiTest {
        tile(fontScale = 2f) {
            VideoBadge(3_723_000)
            VideoBadge(83_000)
        }
        onNodeWithText("1:02:03", useUnmergedTree = true).assertIsNotDisplayed()
        onNodeWithText("1:23", useUnmergedTree = true).assertIsDisplayed()
        assertEveryIconShows(2)
    }

    @Test
    fun whileSelectingTheLengthKeepsClearOfTheSelectionMark() = runComposeUiTest {
        tile {
            VideoBadge(83_000, selecting = true)
            VideoBadge(3_723_000, selecting = true)
            VideoBadge(3_723_000)
        }
        val short = onNodeWithText("1:23", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
        assertTrue(short.left >= 30.dp, "starts right of the mark: $short")
        val long = onAllNodesWithText("1:02:03", useUnmergedTree = true)
        long[0].assertIsNotDisplayed()
        long[1].assertIsDisplayed()
        assertEveryIconShows(3)
    }
}
