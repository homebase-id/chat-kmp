package id.homebase.core.ui.screens.moments

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.core.moments.MomentsAlbumZoom
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class MomentsAlbumRotationTest {

    @Test
    fun `rotating the album from landscape to portrait does not crash`() = runDesktopComposeUiTest(400, 800) {
        var wide by mutableStateOf(true)
        val moments = listOf(testMoment())
        mainClock.autoAdvance = false
        setContent {
            HomebaseTheme(darkTheme = true) {
                MomentsAlbumGrid(moments, MomentsAlbumZoom.Day, onZoomChange = {}, onOpenMoment = { _, _ -> }, wide = wide)
            }
        }
        mainClock.advanceTimeBy(500)
        // The cell whose corners animate is on screen, before the flip and after it.
        onNodeWithText("A note", substring = true, useUnmergedTree = true).assertExists()
        wide = false
        repeat(90) { mainClock.advanceTimeByFrame() }
        onNodeWithText("A note", substring = true, useUnmergedTree = true).assertExists()
    }
}
