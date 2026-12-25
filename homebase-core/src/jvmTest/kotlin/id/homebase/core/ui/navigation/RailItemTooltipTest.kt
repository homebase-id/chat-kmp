package id.homebase.core.ui.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.moveTo
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import androidx.compose.ui.unit.dp
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class RailItemTooltipTest {

    @Test
    fun hoveringARailItemShowsItsAppName() = runComposeUiTest {
        setContent {
            MaterialTheme {
                Column(Modifier.padding(80.dp)) {
                    listOf(TopLevelRoute.Chat, TopLevelRoute.Feed).forEach { route ->
                        RailItem(route, selected = false, showCallsBadge = false, showEmailBadge = false, showLocationBadge = false, onClick = {})
                    }
                }
            }
        }
        onNodeWithContentDescription("Feed").performMouseInput { moveTo(center) }
        waitUntilAtLeastOneExists(hasText("Feed"), timeoutMillis = 3_000)
    }
}
