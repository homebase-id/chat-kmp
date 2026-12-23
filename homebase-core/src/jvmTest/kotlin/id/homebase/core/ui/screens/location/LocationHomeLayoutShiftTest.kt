package id.homebase.core.ui.screens.location

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class LocationHomeLayoutShiftTest {

    @Test
    fun `a suggestion arriving after the first frame leaves the tiles where they were`() =
        runSkikoComposeUiTest(size = Size(400f, 800f)) {
            var suggestionShown by mutableStateOf(false)
            setContent {
                MaterialTheme {
                    LocationTileHomeContent(
                        uiState = LocationUiState(),
                        innerPadding = PaddingValues(),
                        onOpenEmergency = {},
                        onOpenHistory = {},
                        onOpenLiveSharing = {},
                        onOpenSettings = {},
                        suggestion = {
                            if (suggestionShown) Box(Modifier.fillMaxWidth().height(120.dp))
                        },
                    )
                }
            }
            val tile = onNodeWithText("Emergency location")
            val before = tile.getBoundsInRoot()

            suggestionShown = true
            waitForIdle()

            assertEquals(before, tile.getBoundsInRoot())
        }
}
