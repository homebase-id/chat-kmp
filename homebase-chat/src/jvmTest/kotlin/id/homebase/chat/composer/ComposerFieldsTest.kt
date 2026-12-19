package id.homebase.chat.composer

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class ComposerFieldsTest {

    @Test
    fun theTitlePlaceholder_showsOnlyWhileEmpty_andTypingLandsInTheState() = runComposeUiTest {
        val state = TextFieldState()
        setContent {
            MaterialTheme { ComposerTitleField(state = state, placeholder = "Title", brand = Color.Blue) }
        }
        onNodeWithText("Title").assertExists()
        onNode(hasSetTextAction()).performTextInput("Second breakfast")
        onNodeWithText("Title").assertDoesNotExist()
        assertEquals("Second breakfast", state.text.toString())
    }

    @Test
    fun aMultiLineRowField_keepsLineBreaks() = runComposeUiTest {
        val state = TextFieldState()
        setContent {
            MaterialTheme {
                Row {
                    ComposerEditableField(state = state, placeholder = "Notes", singleLine = false, cursorColor = Color.Blue)
                }
            }
        }
        onNodeWithText("Notes").assertExists()
        onNode(hasSetTextAction()).performTextInput("Bring\nrope")
        assertEquals("Bring\nrope", state.text.toString())
    }

    @Test
    fun theCodePointCap_cutsTheEnd_withoutSplittingAnEmoji() = runComposeUiTest {
        val state = TextFieldState()
        setContent {
            MaterialTheme {
                Row {
                    ComposerEditableField(
                        state = state,
                        placeholder = "Option",
                        singleLine = true,
                        cursorColor = Color.Blue,
                        inputTransformation = maxCodePoints(4),
                    )
                }
            }
        }
        val field = onNode(hasSetTextAction())
        field.performTextReplacement("ab🍕cdef")
        assertEquals("ab🍕c", state.text.toString())
        field.performTextReplacement("abc")
        assertEquals("abc", state.text.toString())
        field.performTextReplacement("\uD83C\uDF55\uD83C\uDF55\uD83C\uDF55")
        assertEquals("\uD83C\uDF55\uD83C\uDF55\uD83C\uDF55", state.text.toString())
    }

    @Test
    fun typingInTheMiddleOfAFullField_keepsTheCursorWhereItWas() = runComposeUiTest {
        val state = TextFieldState("abcd")
        setContent {
            MaterialTheme {
                Row {
                    ComposerEditableField(
                        state = state,
                        placeholder = "Option",
                        singleLine = true,
                        cursorColor = Color.Blue,
                        inputTransformation = maxCodePoints(4),
                    )
                }
            }
        }
        onNode(hasSetTextAction()).performTextInputSelection(TextRange(1))
        onNode(hasSetTextAction()).performTextInput("x")
        assertEquals("axbc", state.text.toString())
        assertEquals(TextRange(2), state.selection)
    }
}
