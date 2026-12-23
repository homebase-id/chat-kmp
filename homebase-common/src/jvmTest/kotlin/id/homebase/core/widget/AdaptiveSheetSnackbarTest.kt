package id.homebase.core.widget

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class AdaptiveSheetSnackbarTest {

    private val message = "Couldn't move it."

    @Test
    fun aMessageShowsOnceWithTwoSheetsOpenAsABottomSheet() = runSkikoComposeUiTest(Size(400f, 800f)) { twoSheetsShowItOnce() }

    @Test
    fun aMessageShowsOnceWithTwoSheetsOpenAsADialog() = runSkikoComposeUiTest(Size(1000f, 800f)) { twoSheetsShowItOnce() }

    private fun SkikoComposeUiTest.twoSheetsShowItOnce() {
        val host = SnackbarHostState()
        var second by mutableStateOf(false)
        setContent {
            MaterialTheme {
                ProvideScreenSnackbar(host) {
                    ScreenSnackbarHost(host)
                    AdaptiveSheet(onDismiss = {}) { Text("first") }
                    if (second) AdaptiveSheet(onDismiss = {}) { Text("second") }
                }
                LaunchedEffect(Unit) { host.showSnackbar(message, duration = SnackbarDuration.Indefinite) }
            }
        }
        waitUntilExactlyOneExists(hasText(message), timeoutMillis = 5_000)

        second = true
        waitUntilExactlyOneExists(hasText("second"), timeoutMillis = 5_000)
        waitUntilExactlyOneExists(hasText(message), timeoutMillis = 5_000)
    }
}
