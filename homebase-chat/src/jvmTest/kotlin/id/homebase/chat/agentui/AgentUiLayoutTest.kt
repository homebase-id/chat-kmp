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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AgentUiLayoutTest {
    private fun ComposeUiTest.show(tree: AgentUiTree, images: Map<String, HomebaseImageData> = emptyMap()) = setContent {
        KoinIsolatedContext(OfflineAvatarKoin) {
            HomebaseTheme(darkTheme = false) {
                Box(Modifier.width(328.dp)) {
                    AgentUiTreeView(
                        tree = tree,
                        inputs = remember { AgentUiInputState(tree.inputs) },
                        imageData = { images[it] },
                        enabled = true,
                        pendingActionIds = emptySet(),
                        onAction = {},
                    )
                }
            }
        }
    }

    private fun imageSize(width: Int, height: Int): Pair<Int, Int> {
        var size = 0 to 0
        runComposeUiTest {
            show(
                valid(tree("""{"id":"root","type":"image","payloadKey":"chat_web0","alt":"Cover"}""")),
                mapOf("chat_web0" to HomebaseImageData.pending("no-such-file.jpg", EmbeddedThumb(width, height))),
            )
            val bounds = onNodeWithContentDescription("Cover").getUnclippedBoundsInRoot()
            size = Math.round(bounds.width.value) to Math.round(bounds.height.value)
        }
        return size
    }

    @Test fun an_image_keeps_its_own_shape_up_to_the_height_cap() {
        assertEquals(328 to 185, imageSize(1600, 900), "landscape")
        assertEquals(320 to 320, imageSize(1080, 1080), "square")
        assertEquals(256 to 320, imageSize(1080, 1350), "portrait")
        assertEquals(180 to 320, imageSize(400, 4000), "a very tall one stops at 9:16")
        assertEquals(328 to 109, imageSize(4000, 400), "a very wide one stops at 3:1")
    }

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
