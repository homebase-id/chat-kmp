package id.homebase.core.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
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
                HomebaseIdField(homebaseId = homebaseId, onHomebaseIdChange = { homebaseId = it })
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
}
