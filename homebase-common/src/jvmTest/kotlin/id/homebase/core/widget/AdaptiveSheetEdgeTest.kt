package id.homebase.core.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AdaptiveSheetEdgeTest {

    private val compactPhone = Size(400f, 800f)

    private fun restsWhereItSaid(height: Dp, expandFully: Boolean = false) = runSkikoComposeUiTest(size = compactPhone) {
        val edge = AdaptiveSheetEdge()
        var said: Float? = null
        mainClock.autoAdvance = false
        setContent {
            MaterialTheme {
                AdaptiveSheet(onDismiss = {}, expandFully = expandFully, edge = edge) {
                    Box(Modifier.fillMaxWidth().height(height))
                }
            }
        }
        repeat(10) { if (said == null) mainClock.advanceTimeByFrame().also { said = edge.restTop } }
        assertTrue(edge.top!! > said!!, "known while the sheet is still climbing")
        mainClock.autoAdvance = true
        waitForIdle()

        assertTrue(edge.isSettledOpen)
        assertTrue(abs(edge.top!! - said!!) < 1f, "said ${said}, rests at ${edge.top}")
        assertEquals(said, edge.restTop)
    }

    @Test
    fun aSheetTallerThanHalfRestsHalfOpen() = restsWhereItSaid(height = 600.dp)

    @Test
    fun aShortSheetRestsOnItsOwnHeight() = restsWhereItSaid(height = 200.dp)

    @Test
    fun aSheetThatExpandsFullyRestsOpen() = restsWhereItSaid(height = 600.dp, expandFully = true)

    @Test
    fun aShortSheetThatGrowsPastHalfWhileOpeningRestsHalfOpen() = runSkikoComposeUiTest(size = compactPhone) {
        val edge = AdaptiveSheetEdge()
        var height by mutableStateOf(200.dp)
        mainClock.autoAdvance = false
        setContent {
            MaterialTheme {
                AdaptiveSheet(onDismiss = {}, edge = edge) { Box(Modifier.fillMaxWidth().height(height)) }
            }
        }
        repeat(10) { if (edge.restTop == null) mainClock.advanceTimeByFrame() }
        height = 600.dp
        mainClock.advanceTimeByFrame()
        val said = edge.restTop!!
        assertTrue(edge.top!! > said, "known while the sheet is still climbing")
        mainClock.autoAdvance = true
        waitForIdle()

        assertTrue(abs(edge.top!! - said) < 1f, "said $said, rests at ${edge.top}")
    }

    @Test
    fun aClosedSheetHasNoRest() = runSkikoComposeUiTest(size = compactPhone) {
        val edge = AdaptiveSheetEdge()
        var shown by mutableStateOf(true)
        setContent {
            MaterialTheme {
                if (shown) AdaptiveSheet(onDismiss = {}, edge = edge) { Box(Modifier.fillMaxWidth().height(200.dp)) }
            }
        }
        waitForIdle()
        assertNotNull(edge.restTop)
        shown = false
        waitForIdle()
        assertNull(edge.restTop)
    }
}
