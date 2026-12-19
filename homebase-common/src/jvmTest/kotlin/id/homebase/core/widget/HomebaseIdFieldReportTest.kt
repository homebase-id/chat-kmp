package id.homebase.core.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class HomebaseIdFieldReportTest {

    @Test
    fun twoEditsInOneFrame_reportTheLastId_evenWhenItIsTheOneComposed() = runComposeUiTest {
        var homebaseId by mutableStateOf("frodo")
        setContent {
            MaterialTheme {
                HomebaseIdField(initialHomebaseId = homebaseId, onHomebaseIdChange = { homebaseId = it })
            }
        }
        waitForIdle()
        mainClock.autoAdvance = false
        val field = onNode(hasSetTextAction())
        field.performTextReplacement("frodox")
        // Differs from the text on screen, but its id is the one the last composition passed in.
        field.performTextReplacement("frodo ")
        mainClock.autoAdvance = true
        waitForIdle()
        assertEquals("frodo", homebaseId)
    }

    @Test
    fun aSeededField_reportsNothingUntilEdited_thenTheCleanedId() = runComposeUiTest {
        val reports = mutableListOf<String>()
        setContent {
            MaterialTheme {
                HomebaseIdField(initialHomebaseId = "Frodo.DotYou.Cloud", onHomebaseIdChange = { reports += it })
            }
        }
        waitForIdle()
        assertEquals(emptyList(), reports)
        onNode(hasSetTextAction()).performTextReplacement("Sam DotYou..Cloud")
        waitForIdle()
        assertEquals(listOf("sam.dotyou.cloud"), reports)
    }

    @Test
    fun aTypedSpace_showsAsADot() = runComposeUiTest {
        setContent {
            MaterialTheme {
                HomebaseIdField(initialHomebaseId = "", onHomebaseIdChange = {})
            }
        }
        val field = onNode(hasSetTextAction())
        field.performTextInput("frodo dotyou")
        onNodeWithText("frodo.dotyou").assertExists()
    }

    @Test
    fun aTrailingPeriodOrSpace_isNotPartOfTheReportedId() = runComposeUiTest {
        val reports = mutableListOf<String>()
        setContent {
            MaterialTheme {
                HomebaseIdField(initialHomebaseId = "", onHomebaseIdChange = { reports += it })
            }
        }
        val field = onNode(hasSetTextAction())
        field.performTextReplacement("frodo.dotyou.")
        waitForIdle()
        field.performTextReplacement("sam dotyou ")
        waitForIdle()
        assertEquals(listOf("frodo.dotyou", "sam.dotyou"), reports)
    }
}
