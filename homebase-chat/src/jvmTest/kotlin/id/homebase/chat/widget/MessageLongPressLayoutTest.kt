package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class MessageLongPressLayoutTest {

    private var visible by mutableStateOf(true)
    private lateinit var handback: BubbleHandback

    // Row at (0,0)-(40,40); the overlay is offset (30,10), so the bubble, kept level with the row but not above
    // the overlay's top, rests at (30,10)-(70,50).
    private fun SkikoComposeUiTest.setUpRowAndOverlay() {
        setContent {
            MaterialTheme {
                handback = rememberBubbleHandback()
                handback.active = visible
                Box(Modifier.size(200.dp).background(Color.White).testTag(ROOT)) {
                    Box(Modifier.size(40.dp).handbackSource(handback).background(Color.Red))
                    // As in PopupWithScrim: no parent fade, so each child's own exit is what's measured.
                    AnimatedVisibility(visible, enter = EnterTransition.None, exit = ExitTransition.None) {
                        Box(Modifier.offset(30.dp, 10.dp)) {
                            MessageLongPressLayout(
                                handback = handback,
                                alignEnd = false,
                                reactionMenu = null,
                                bubble = { HandbackBubble(handback) },
                                actionMenu = { Box(Modifier.size(40.dp).testTag(MENU)) },
                            )
                        }
                    }
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun `the real row is hidden and the snapshot sits at the lifted spot while the overlay is up`() =
        runSkikoComposeUiTest {
            setUpRowAndOverlay()

            assertTrue(handback.hidden)
            assertFalse(redAt(10, 10), "the real row is still drawn under the overlay")
            assertTrue(redAt(50, 30), "the recorded bubble should be drawn at the lifted spot")
        }

    @Test
    fun `the snapshot lands on the row while the menu is still shrinking, then the row is restored`() =
        runSkikoComposeUiTest {
            setUpRowAndOverlay()

            mainClock.autoAdvance = false
            visible = false
            mainClock.advanceTimeBy(160)

            onNodeWithTag(MENU).assertExists("the menu's 220ms shrink should still be running")
            assertTrue(handback.hidden, "the row must stay hidden until the snapshot is home")
            assertTrue(redAt(10, 10), "the snapshot should be back over the row")
            assertFalse(redAt(50, 30), "only one bubble may be visible")

            mainClock.autoAdvance = true
            waitForIdle()

            assertFalse(handback.hidden, "the row was never restored after the overlay closed")
            assertTrue(redAt(10, 10), "the restored row should draw its own content")
            assertFalse(redAt(50, 30))
        }

    // The Android press shrink scales the row around its centre, so the copy must appear exactly there.
    @Test
    fun `the snapshot starts at the pressed size around the row's centre`() = runSkikoComposeUiTest {
        var shown by mutableStateOf(false)
        setContent {
            MaterialTheme {
                handback = rememberBubbleHandback()
                handback.active = true
                Box(Modifier.size(200.dp).background(Color.White).testTag(ROOT)) {
                    Box(Modifier.size(160.dp).handbackSource(handback).background(Color.Red))
                    AnimatedVisibility(shown, enter = EnterTransition.None, exit = ExitTransition.None) {
                        MessageLongPressLayout(
                            handback = handback,
                            alignEnd = false,
                            reactionMenu = null,
                            bubble = { HandbackBubble(handback) },
                            actionMenu = { Box(Modifier.size(1.dp)) },
                        )
                    }
                }
            }
        }
        waitForIdle()
        mainClock.autoAdvance = false
        shown = true
        mainClock.advanceTimeByFrame()

        assertTrue(handback.hidden)
        assertFalse(redAt(1, 1), "0.95 around the centre leaves a 4dp margin at the top-left")
        assertTrue(redAt(154, 154), "0.95 around the centre reaches 156dp")
    }

    @Test
    fun `a tall bubble is shrunk to fit between the reaction bar and the menu`() = runSkikoComposeUiTest {
        setContent {
            MaterialTheme {
                val tall = rememberBubbleHandback()
                tall.active = true
                Box(Modifier.size(200.dp).testTag(ROOT)) {
                    Box(Modifier.size(40.dp, 180.dp).handbackSource(tall).background(Color.Red))
                    AnimatedVisibility(true, enter = EnterTransition.None, exit = ExitTransition.None) {
                        MessageLongPressLayout(
                            handback = tall,
                            alignEnd = false,
                            reactionMenu = { _, _ -> Box(Modifier.size(100.dp, 30.dp).testTag(BAR)) },
                            bubble = { Box(Modifier.testTag(BUBBLE)) { HandbackBubble(tall) } },
                            actionMenu = { Box(Modifier.size(80.dp, 60.dp).testTag(MENU)) },
                        )
                    }
                }
            }
        }
        waitForIdle()

        val bar = onNodeWithTag(BAR).getBoundsInRoot()
        val bubble = onNodeWithTag(BUBBLE).getBoundsInRoot()
        val menu = onNodeWithTag(MENU).getBoundsInRoot()
        assertTrue(bar.top >= 0.dp, "the reaction bar is pushed off the top: $bar")
        assertTrue(bubble.top >= bar.bottom, "the reaction bar covers the bubble: $bar over $bubble")
        assertTrue(menu.top >= bubble.bottom, "the menu covers the bubble: $menu over $bubble")
        assertTrue(menu.bottom <= 200.dp, "the menu runs off the bottom: $menu")
        assertTrue(bubble.height < 180.dp && bubble.height > 0.dp, "the bubble should be shrunk, not cut: $bubble")
    }

    @Test
    fun `in a short window the menu keeps room next to a tall bubble`() = runSkikoComposeUiTest {
        setContent {
            MaterialTheme {
                val tall = rememberBubbleHandback()
                tall.active = true
                Box(Modifier.size(200.dp, 150.dp)) {
                    Box(Modifier.size(40.dp, 180.dp).handbackSource(tall).background(Color.Red))
                    AnimatedVisibility(true, enter = EnterTransition.None, exit = ExitTransition.None) {
                        MessageLongPressLayout(
                            handback = tall,
                            alignEnd = false,
                            reactionMenu = { _, _ -> Box(Modifier.size(100.dp, 30.dp)) },
                            bubble = { HandbackBubble(tall) },
                            actionMenu = { Box(Modifier.size(80.dp, 200.dp).testTag(MENU)) },
                        )
                    }
                }
            }
        }
        waitForIdle()

        val menu = onNodeWithTag(MENU).getBoundsInRoot()
        assertTrue(menu.height >= 40.dp, "the menu is squeezed out by the bubble: $menu")
    }

    @Test
    fun `a message with room around it stays where it was, the bar just above and the menu just below`() =
        runSkikoComposeUiTest {
            val (bar, bubble, menu) = placeRowAt(rowTopDp = 150)

            assertEquals(150.dp, bubble.top, "the bubble should stay level with its row: $bubble")
            assertEquals(138.dp, bar.bottom, "the bar should sit 12dp above the bubble: $bar")
            assertEquals(202.dp, menu.top, "the menu should sit 12dp below the bubble: $menu")
        }

    @Test
    fun `a message near the bottom is lifted only as far as the menu needs`() = runSkikoComposeUiTest {
        val (bar, bubble, menu) = placeRowAt(rowTopDp = 340)

        assertEquals(400.dp, menu.bottom, "the menu should end at the bottom edge: $menu")
        assertEquals(288.dp, bubble.top, "the bubble should be lifted just enough: $bubble")
        assertEquals(276.dp, bar.bottom, "the bar should stay 12dp above the bubble: $bar")
    }

    private fun SkikoComposeUiTest.placeRowAt(rowTopDp: Int): List<DpRect> {
        setContent {
            MaterialTheme {
                val row = rememberBubbleHandback()
                row.active = true
                Box(Modifier.size(200.dp, 400.dp)) {
                    Box(Modifier.offset(y = rowTopDp.dp).size(40.dp).handbackSource(row))
                    AnimatedVisibility(true, enter = EnterTransition.None, exit = ExitTransition.None) {
                        MessageLongPressLayout(
                            handback = row,
                            alignEnd = false,
                            reactionMenu = { _, _ -> Box(Modifier.size(100.dp, 30.dp).testTag(BAR)) },
                            bubble = { Box(Modifier.testTag(BUBBLE)) { HandbackBubble(row) } },
                            actionMenu = { Box(Modifier.size(80.dp, 60.dp).testTag(MENU)) },
                        )
                    }
                }
            }
        }
        waitForIdle()
        return listOf(BAR, BUBBLE, MENU).map { onNodeWithTag(it).getBoundsInRoot() }
    }

    private fun SkikoComposeUiTest.redAt(xDp: Int, yDp: Int): Boolean {
        val pixels = onNodeWithTag(ROOT).captureToImage().toPixelMap()
        val scale = pixels.width / 200f
        val p = pixels[(xDp * scale).toInt(), (yDp * scale).toInt()]
        return p.red > 0.9f && p.green < 0.2f
    }

    private companion object {
        const val ROOT = "root"
        const val MENU = "menu"
        const val BAR = "bar"
        const val BUBBLE = "bubble"
    }
}
