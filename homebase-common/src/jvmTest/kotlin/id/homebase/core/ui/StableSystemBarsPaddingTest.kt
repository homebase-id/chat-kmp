package id.homebase.core.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class StableSystemBarsPaddingTest {

    @Test
    fun theRoomStaysWhenTheSafeAreaShrinksWithTheStatusBar() = runComposeUiTest {
        var statusBar by mutableStateOf(20.dp)
        var padding = PaddingValues()
        setContent { padding = WindowInsets(top = statusBar).largestAtThisWindowSize() }
        waitForIdle()
        assertEquals(20.dp, padding.calculateTopPadding())

        statusBar = 0.dp
        waitForIdle()
        assertEquals(20.dp, padding.calculateTopPadding())
    }
}
