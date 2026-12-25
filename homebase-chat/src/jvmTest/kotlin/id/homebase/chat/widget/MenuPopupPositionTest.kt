package id.homebase.chat.widget

import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val WINDOW = IntSize(1000, 800)
private val MENU = IntSize(200, 300)

@OptIn(ExperimentalTestApi::class)
class MenuPopupPositionTest {

    private fun position(point: IntOffset?, anchor: IntRect = IntRect(600, 700, 900, 760), rtl: Boolean = false) =
        MenuPositionProvider(point).calculatePosition(
            anchor, WINDOW, if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr, MENU,
        )

    @Test
    fun `opens below the pointer when it fits`() {
        assertEquals(IntOffset(100, 200), position(IntOffset(100, 200)))
    }

    @Test
    fun `opens above the pointer near the window's bottom`() {
        assertEquals(IntOffset(100, 700 - MENU.height), position(IntOffset(100, 700)))
    }

    @Test
    fun `without a pointer it opens above the anchor near the window's bottom`() {
        assertEquals(IntOffset(600, 700 - MENU.height), position(null))
    }

    @Test
    fun `without a pointer it opens from the anchor's top start edge`() {
        assertEquals(IntOffset(600, 100), position(null, IntRect(600, 100, 900, 160)))
        assertEquals(IntOffset(900 - MENU.width, 100), position(null, IntRect(600, 100, 900, 160), rtl = true))
    }

    @Test
    fun `a window too short for either side pins the menu to the top`() {
        val tall = IntSize(200, 900)
        val y = MenuPositionProvider(IntOffset(0, 500)).calculatePosition(
            IntRect.Zero, WINDOW, LayoutDirection.Ltr, tall,
        ).y
        assertEquals(0, y)
    }

    @Test
    fun `a menu opened from a row at the window's bottom opens above it`() = runComposeUiTest {
        setContent {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
                Box(Modifier.size(40.dp).testTag("anchor")) {
                    MenuPopup(updateTransition(MessagePopupMode.Menu), at = null, onDismissRequest = {}) {
                        Box(Modifier.size(120.dp, 240.dp).testTag("menu"))
                    }
                }
            }
        }
        val anchor = onNodeWithTag("anchor").fetchSemanticsNode().boundsInWindow
        val menu = onNodeWithTag("menu").fetchSemanticsNode().boundsInWindow
        assertTrue(menu.bottom <= anchor.top, "menu $menu should open above the anchor $anchor")
    }
}
