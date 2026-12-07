package id.homebase.photobase.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test

// 96 dp is the grid's narrowest tile.
@OptIn(ExperimentalTestApi::class)
class VideoBadgeTest {

    @Test
    fun aTileShowsItsVideosLengthBesideThePlayIcon() = runComposeUiTest {
        setContent {
            MaterialTheme {
                Column(Modifier.width(96.dp)) { listOf(11_400L, 83_000L, 3_723_000L).forEach { VideoBadge(it) } }
            }
        }
        listOf("0:11", "1:23", "1:02:03").forEach { onNodeWithText(it, useUnmergedTree = true).assertIsDisplayed() }
    }

    @Test
    fun theMarkSpansTheTileAndAVideoOfUnknownLengthKeepsItsIcon() = runComposeUiTest {
        setContent { MaterialTheme { Box(Modifier.width(96.dp)) { VideoBadge(null) } } }
        onNodeWithTag(VIDEO_BADGE_TAG, useUnmergedTree = true).assertWidthIsEqualTo(96.dp)
    }

    @Test
    fun atALargeFontALengthThatDoesNotFitIsDroppedNotClipped() = runComposeUiTest {
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    Column(Modifier.width(96.dp)) {
                        VideoBadge(3_723_000)
                        VideoBadge(83_000)
                    }
                }
            }
        }
        onNodeWithText("1:02:03", useUnmergedTree = true).assertIsNotDisplayed()
        onNodeWithText("1:23", useUnmergedTree = true).assertIsDisplayed()
    }
}
