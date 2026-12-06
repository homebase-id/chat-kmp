package id.homebase.core.ui

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import id.homebase.core.widget.ScreenBackHandler
import id.homebase.core.widget.SystemBack
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class, ExperimentalSharedTransitionApi::class)
class ViewerHostTest {

    private var open by mutableStateOf<Any?>(null)
    private var screenBacks = 0
    private var viewerBacks = 0
    private var viewerHandlesBack by mutableStateOf(false)
    private val screenViewers = ScreenViewers()

    private val back = SystemBack()

    private fun run(block: SkikoComposeUiTest.() -> Unit) = runSkikoComposeUiTest {
        mainClock.autoAdvance = false
        setContent {
            back.Attach()
            ScreenBackHandler { screenBacks++ }
            CompositionLocalProvider(LocalScreenViewers provides screenViewers) {
                ViewerHost(
                    open = open,
                    onClose = { open = null },
                    viewer = { item, _, _ ->
                        val first = remember { item }
                        BasicText("viewer $item, first $first")
                        if (viewerHandlesBack) ScreenBackHandler { viewerBacks++ }
                    },
                ) { _, _ ->
                    var taps by rememberSaveable { mutableStateOf(0) }
                    BasicText("screen $taps", Modifier.clickable { taps++ })
                }
            }
        }
        mainClock.advanceTimeBy(1_000)
        block()
    }

    private fun SkikoComposeUiTest.openViewer() {
        open = "photo"
        mainClock.advanceTimeBy(1_000)
    }

    @Test
    fun theViewerReplacesTheScreenAndTakesTheWindow() = run {
        onAllNodesWithText("screen 0").assertCountEquals(1)
        assertEquals(false, screenViewers.open)
        openViewer()
        onAllNodesWithText("viewer photo, first photo").assertCountEquals(1)
        onAllNodesWithText("screen 0").assertCountEquals(0)
        assertEquals(true, screenViewers.open)
    }

    @Test
    fun backClosesTheViewerNotTheScreen() = run {
        openViewer()
        back.press()
        mainClock.advanceTimeBy(1_000)
        assertEquals(null, open)
        assertEquals(0, screenBacks)
        onAllNodesWithText("screen 0").assertCountEquals(1)
        assertEquals(false, screenViewers.open)
    }

    @Test
    fun theScreenComesBackWithWhatItSaved() = run {
        onNodeWithText("screen 0").performClick()
        mainClock.advanceTimeBy(100)
        openViewer()
        onAllNodesWithText("screen 1").assertCountEquals(0)
        open = null
        mainClock.advanceTimeBy(1_000)
        onAllNodesWithText("screen 1").assertCountEquals(1)
    }

    @Test
    fun theViewersOwnBackHandlerComesBeforeTheHosts() = run {
        viewerHandlesBack = true
        openViewer()
        back.press()
        mainClock.advanceTimeBy(1_000)
        assertEquals(1, viewerBacks)
        assertEquals("photo", open)
    }

    @Test
    fun oneViewerStaysComposedAcrossItemsOfAKindAndANewOneOpensForAnotherKind() = run {
        openViewer()
        open = "next photo"
        mainClock.advanceTimeBy(1_000)
        onAllNodesWithText("viewer next photo, first photo").assertCountEquals(1)
        open = 7
        mainClock.advanceTimeBy(1_000)
        onAllNodesWithText("viewer 7, first 7").assertCountEquals(1)
    }

    @Test
    fun anItemThatChangesMidFlightKeepsTheScreenUnderTheViewer() = run {
        open = "photo"
        mainClock.advanceTimeBy(64)
        onAllNodesWithText("screen 0").assertCountEquals(1)
        open = "next photo"
        mainClock.advanceTimeBy(64)
        onAllNodesWithText("screen 0").assertCountEquals(1)
        onAllNodesWithText("viewer next photo, first photo").assertCountEquals(1)
    }

    @Test
    fun aViewerGivingWayToAnotherKindKeepsItsOwnItem() = run {
        openViewer()
        open = 7
        mainClock.advanceTimeBy(64)
        onAllNodesWithText("viewer photo, first photo").assertCountEquals(1)
        onAllNodesWithText("viewer 7, first 7").assertCountEquals(1)
    }

    @Test
    fun aClosingViewerKeepsItsItemWhileItFades() = run {
        openViewer()
        open = null
        mainClock.advanceTimeBy(64)
        onAllNodesWithText("viewer photo, first photo").assertCountEquals(1)
    }

    @Test
    fun aSecondBackWhileTheViewerFadesOutReachesTheScreen() = run {
        openViewer()
        back.press()
        mainClock.advanceTimeBy(64)
        onAllNodesWithText("viewer photo, first photo").assertCountEquals(1)
        back.press()
        assertEquals(1, screenBacks)
    }
}
