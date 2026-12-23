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
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import coil3.ColorImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.chat.agentui.AgentUiFixtures.tree
import id.homebase.chat.agentui.AgentUiFixtures.valid
import id.homebase.chat.widget.OfflineAvatarKoin
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.image.ImageSize
import id.homebase.core.ui.theme.HomebaseTheme
import org.koin.compose.KoinIsolatedContext
import org.koin.core.KoinApplication
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AgentUiLayoutTest {
    private fun ComposeUiTest.show(tree: AgentUiTree, koin: KoinApplication = OfflineAvatarKoin, image: (String) -> HomebaseImageData? = { null }) = setContent {
        KoinIsolatedContext(koin) {
            HomebaseTheme(darkTheme = false) {
                Box(Modifier.width(328.dp)) {
                    AgentUiTreeView(
                        tree = tree,
                        inputs = remember { AgentUiInputState(tree.inputs) },
                        imageData = image,
                        enabled = true,
                        pendingActionIds = emptySet(),
                        onAction = {},
                    )
                }
            }
        }
    }

    private fun image(width: Int, height: Int) = HomebaseImageData.pending("no-such-file.jpg", EmbeddedThumb(width, height))

    private fun assertImageSize(expected: Pair<Int, Int>, width: Int, height: Int) = runComposeUiTest {
        show(
            valid(tree("""{"id":"root","type":"image","payloadKey":"chat_web0","alt":"Cover"}""")),
        ) { image(width, height) }
        val bounds = onNodeWithContentDescription("Cover").getUnclippedBoundsInRoot()
        assertEquals(expected, bounds.width.value.roundToInt() to bounds.height.value.roundToInt())
    }

    @Test fun a_landscape_image_fills_the_width() = assertImageSize(328 to 185, 1600, 900)

    @Test fun a_square_image_stops_at_the_height_cap() = assertImageSize(320 to 320, 1080, 1080)

    @Test fun a_portrait_image_keeps_its_shape() = assertImageSize(256 to 320, 1080, 1350)

    @Test fun a_very_tall_image_stops_at_9_16() = assertImageSize(180 to 320, 400, 4000)

    @Test fun a_very_wide_image_stops_at_3_1() = assertImageSize(328 to 109, 4000, 400)

    @Test fun a_picture_row_is_as_tall_as_its_tallest_picture_before_it_is_scrolled_to() = runComposeUiTest {
        val images = listOf("Wide" to image(1600, 900), "Wide too" to image(1600, 900), "Tall" to image(1080, 1350))
        show(
            valid(
                tree(
                    """{"id":"root","type":"column","children":["pics","below"]}""",
                    """{"id":"pics","type":"list","direction":"horizontal","children":["i0","i1","i2"]}""",
                    *images.mapIndexed { i, (alt) -> """{"id":"i$i","type":"image","payloadKey":"chat_web$i","alt":"$alt"}""" }.toTypedArray(),
                    """{"id":"below","type":"text","markdown":"Below"}""",
                ),
                images.indices.map { "chat_web$it" }.toSet(),
            ),
        ) { key -> images[key.removePrefix("chat_web").toInt()].second }
        val before = onNodeWithText("Below").getUnclippedBoundsInRoot().top
        assertTrue(before >= 320.dp, "$before")
        onNodeWithContentDescription("Tall").performScrollTo()
        assertEquals(before, onNodeWithText("Below").getUnclippedBoundsInRoot().top)
    }

    private fun loadsFullPayload(json: String): Boolean {
        val loaded = mutableListOf<HomebaseImageData>()
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE).components {
            add(
                object : Interceptor {
                    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                        loaded += chain.request.data as HomebaseImageData
                        return SuccessResult(ColorImage(width = 80, height = 100), chain.request, DataSource.NETWORK)
                    }
                },
            )
        }.build()
        val data = image(80, 100).copy(
            pendingFileUri = null,
            payloadKey = "chat_web0",
            availableThumbSizes = listOf(ImageSize(80, 100)),
            finalImageSize = ImageSize(1080, 1350),
            payloadBytes = 1_000,
            payloadContentType = "image/jpeg",
        )
        runComposeUiTest {
            show(valid(tree(json, """{"id":"pic","type":"image","payloadKey":"chat_web0","alt":"Cover"}""")), koinApplication { modules(module { single { loader } }) }) { data }
            waitForIdle()
            mainClock.advanceTimeBy(5_000)
            waitForIdle()
        }
        assertTrue(loaded.isNotEmpty())
        return loaded.any { it.loadFullPayload }
    }

    @Test fun only_a_picture_outside_a_scrolling_row_loads_its_full_payload() {
        assertTrue(loadsFullPayload("""{"id":"root","type":"column","children":["pic"]}"""))
        assertFalse(loadsFullPayload("""{"id":"root","type":"list","direction":"horizontal","children":["pic"]}"""))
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
