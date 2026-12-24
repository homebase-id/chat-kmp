package id.homebase.chat.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AttachmentOptionsTest {

    private fun ComposeUiTest.setOptions(
        onGalleryClick: () -> Unit = {},
        onFileClick: () -> Unit = {},
        onContactClick: () -> Unit = {},
    ) = setContent {
        MaterialTheme {
            AttachmentOptions(
                attachmentActions(onGalleryClick, onFileClick, onContactClick, {}, {}, {}, {}, {}),
                onPicked = {},
            )
        }
    }

    @Test
    fun displaysGalleryAndFileOptions() = runComposeUiTest {
        setOptions()
        onNodeWithTag("attachment_gallery").assertExists()
        onNodeWithTag("attachment_file").assertExists()
    }

    @Test
    fun galleryClickCallbackFires() = runComposeUiTest {
        var clicked = false
        setOptions(onGalleryClick = { clicked = true })
        onNodeWithTag("attachment_gallery").performClick()
        assertTrue(clicked)
    }

    @Test
    fun fileClickCallbackFires() = runComposeUiTest {
        var clicked = false
        setOptions(onFileClick = { clicked = true })
        onNodeWithTag("attachment_file").performClick()
        assertTrue(clicked)
    }

    @Test
    fun displaysContactOption() = runComposeUiTest {
        setOptions()
        onNodeWithTag("attachment_contact").assertExists()
    }

    @Test
    fun contactClickCallbackFires() = runComposeUiTest {
        var clicked = false
        setOptions(onContactClick = { clicked = true })
        onNodeWithTag("attachment_contact").performClick()
        assertTrue(clicked)
    }

    @Test
    fun aRowTooNarrowForEveryOptionEndsOnHalfAnOption() {
        for (rowWidth in listOf(320, 360, 393, 430)) {
            val visible = visibleOptions(rowWidth).map { (it.right - it.left) / 72.dp }
            val partial = visible.filter { it < 0.99f }
            assertEquals(1, partial.size, "width $rowWidth: $visible")
            assertTrue(partial.single() in 0.45f..0.55f, "width $rowWidth: $visible")
        }
    }

    @Test
    fun aRowThatFitsEveryOptionAtTighterSpacingShowsThemAllCentred() {
        val count = attachmentActions({}, {}, {}, {}, {}, {}, {}, {}).size
        val rowWidth = 32 + 72 * count + 8 * (count - 1) + 20
        val visible = visibleOptions(rowWidth)
        assertEquals(count, visible.size, "width $rowWidth: $visible")
        assertTrue(visible.all { it.right - it.left >= 71.dp }, "width $rowWidth: $visible")
        val startGap = visible.first().left
        val endGap = rowWidth.dp - visible.last().right
        assertTrue((startGap - endGap).value in -1f..1f, "width $rowWidth: start $startGap, end $endGap")
    }

    private fun visibleOptions(rowWidth: Int): List<DpRect> {
        val actions = attachmentActions({}, {}, {}, {}, {}, {}, {}, {})
        var result = emptyList<DpRect>()
        runComposeUiTest {
            setContent {
                MaterialTheme {
                    Box(Modifier.width(rowWidth.dp)) {
                        AttachmentOptions(actions, onPicked = {})
                    }
                }
            }
            result = actions.map { it.testTag }.mapNotNull { tag ->
                if (onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) return@mapNotNull null
                onNodeWithTag(tag).getBoundsInRoot().takeIf { it.right - it.left > 1.dp }
            }
        }
        return result
    }
}
