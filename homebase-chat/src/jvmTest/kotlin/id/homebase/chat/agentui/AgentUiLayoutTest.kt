package id.homebase.chat.agentui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.chat.agentui.AgentUiFixtures.tree
import id.homebase.chat.agentui.AgentUiFixtures.valid
import id.homebase.chat.widget.OfflineAvatarKoin
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.ui.theme.HomebaseTheme
import org.koin.compose.KoinIsolatedContext
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AgentUiLayoutTest {
    private fun ComposeUiTest.show(tree: AgentUiTree, image: HomebaseImageData? = null) = setContent {
        KoinIsolatedContext(OfflineAvatarKoin) {
            HomebaseTheme(darkTheme = false) {
                Box(Modifier.width(328.dp)) {
                    AgentUiTreeView(
                        tree = tree,
                        inputs = remember { AgentUiInputState(tree.inputs) },
                        imageData = { image },
                        enabled = true,
                        pendingActionIds = emptySet(),
                        onAction = {},
                    )
                }
            }
        }
    }

    private fun assertImageSize(expected: Pair<Int, Int>, width: Int, height: Int) = runComposeUiTest {
        show(
            valid(tree("""{"id":"root","type":"image","payloadKey":"chat_web0","alt":"Cover"}""")),
            HomebaseImageData.pending("no-such-file.jpg", EmbeddedThumb(width, height)),
        )
        val bounds = onNodeWithContentDescription("Cover").getUnclippedBoundsInRoot()
        assertEquals(expected, bounds.width.value.roundToInt() to bounds.height.value.roundToInt())
    }

    @Test fun a_landscape_image_fills_the_width() = assertImageSize(328 to 185, 1600, 900)

    @Test fun a_square_image_stops_at_the_height_cap() = assertImageSize(320 to 320, 1080, 1080)

    @Test fun a_portrait_image_keeps_its_shape() = assertImageSize(256 to 320, 1080, 1350)

    @Test fun a_very_tall_image_stops_at_9_16() = assertImageSize(180 to 320, 400, 4000)

    @Test fun a_very_wide_image_stops_at_3_1() = assertImageSize(328 to 109, 4000, 400)

    private fun factBounds(vararg facts: Pair<String, String>, check: ComposeUiTest.() -> Unit) = runComposeUiTest {
        show(valid(tree("""{"id":"root","type":"facts","items":[${facts.joinToString(",") { """{"label":"${it.first}","value":"${it.second}"}""" }}]}""")))
        check()
    }

    @Test fun fact_values_start_right_after_the_widest_label() = factBounds("Now" to "Beta link", "6 to 9 Jan" to "Hacker News") {
        val widest = onNodeWithText("6 to 9 Jan").getUnclippedBoundsInRoot()
        val first = onNodeWithText("Beta link").getUnclippedBoundsInRoot()
        val second = onNodeWithText("Hacker News").getUnclippedBoundsInRoot()
        assertEquals(first.left, second.left)
        assertEquals(12f, (second.left - widest.right).value, absoluteTolerance = 1.5f)
        assertTrue(first.bottom < second.top)
    }

    @Test fun a_long_fact_label_wraps_and_leaves_the_value_most_of_the_width() {
        val label = "A label that is far too long to sit on one line of a card"
        factBounds(label to "Yes", "Short" to "No") {
            val long = onNodeWithText(label).getUnclippedBoundsInRoot()
            assertTrue(long.width <= 127.dp, "${long.width}")
            assertTrue(long.bottom < onNodeWithText("Short").getUnclippedBoundsInRoot().top)
        }
    }
}
