package id.homebase.chat.widget

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import com.mohamedrejeb.richeditor.model.HeadingStyle
import com.mohamedrejeb.richeditor.model.rememberRichTextState
import id.homebase.core.util.nextInComposerCycle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class RichTextStyleButtonTest {

    @Test
    fun clickCallbackFires() = runComposeUiTest {
        var clicked = false
        setContent {
            MaterialTheme {
                RichTextStyleButton(
                    onClick = { clicked = true },
                    icon = Icons.Filled.FormatBold,
                    contentDescription = "Bold",
                )
            }
        }
        onNodeWithContentDescription("Bold").performClick()
        assertTrue(clicked)
    }

    @Test
    fun disabledButtonDoesNotFireCallback() = runComposeUiTest {
        var clicked = false
        setContent {
            MaterialTheme {
                RichTextStyleButton(
                    onClick = { clicked = true },
                    icon = Icons.Filled.FormatBold,
                    enabled = false,
                    contentDescription = "Bold",
                )
            }
        }
        onNodeWithContentDescription("Bold").performClick()
        assertTrue(!clicked)
    }

    @Test
    fun everyToolbarButtonIsNamedForScreenReaders() = runComposeUiTest {
        setContent {
            MaterialTheme {
                RichTextEditorButtons(state = rememberRichTextState(), enabled = true)
            }
        }
        listOf("Bold", "Italic", "Strikethrough", "Bulleted list", "Numbered list").forEach {
            onNodeWithContentDescription(it).assertExists()
        }
        onAllNodesWithContentDescription("Outlined.", substring = true).assertCountEquals(0)
    }

    @Test
    fun headingCycleReachesH3ThenParagraph() {
        val cycle = generateSequence(HeadingStyle.Normal) { it.nextInComposerCycle() }.take(5).toList()
        assertEquals(
            listOf(HeadingStyle.Normal, HeadingStyle.H1, HeadingStyle.H2, HeadingStyle.H3, HeadingStyle.Normal),
            cycle,
        )
    }
}
