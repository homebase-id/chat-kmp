package id.homebase.core.ui.screens.feed.widget

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.common.OdinId
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.widget.ReactionDisplayItem
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PostReactionsScreenshotTest {
    private val outDir = File("../build/polish-shots").apply { mkdirs() }

    @BeforeTest
    fun startDi() {
        startKoin {
            modules(
                module {
                    single { AvatarResolver(MutableStateFlow(emptyList())) }
                    single<ImageLoader> {
                        ImageLoader.Builder(PlatformContext.INSTANCE)
                            .components { add(Interceptor { ErrorResult(null, it.request, IllegalStateException("offline")) }) }
                            .build()
                    }
                },
            )
        }
    }

    @AfterTest
    fun stopDi() = stopKoin()

    private val heart = "❤️"
    private val laugh = "😆"
    private val party = "🎉"

    private val roster = listOf(
        ReactionDisplayItem("todd.mitchell.demo.rocks", "Todd Mitchell", heart),
        ReactionDisplayItem("todd.mitchell.demo.rocks", "Todd Mitchell", laugh),
        ReactionDisplayItem("todd.mitchell.demo.rocks", "Todd Mitchell", party),
        ReactionDisplayItem("samwise.gamgee.demo.rocks", "Samwise Gamgee", heart),
        ReactionDisplayItem("frodo.baggins.demo.rocks", "Frodo Baggins", laugh),
        ReactionDisplayItem("pippin.took.demo.rocks", "Peregrin Took", party),
    )

    private fun shot(name: String, width: Int, wide: Boolean, dark: Boolean) = runDesktopComposeUiTest(width, 800) {
        setContent {
            HomebaseTheme(darkTheme = dark, followsSystemTheme = false) {
                Box(Modifier.width(width.dp).height(800.dp)) {
                    if (wide) {
                        // The Dialog's own window isn't in the captured scene, so its scrim and surface are drawn here.
                        Box(
                            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            FeedDialogSurface(title = "Reactions", onDismiss = {}, maxWidth = 520.dp, maxHeightFraction = 0.8f) {
                                Reactions(horizontalInset = 16.dp)
                            }
                        }
                    } else {
                        Surface(Modifier.fillMaxSize()) { Column(Modifier.padding(16.dp)) { Reactions() } }
                    }
                }
            }
        }
        waitForIdle()
        // One row per person, however many emojis they used.
        onAllNodesWithText("Todd Mitchell").assertCountEquals(1)
        onAllNodesWithText("Samwise Gamgee").assertCountEquals(1)
        save(name)
        onNodeWithText("$laugh 2").performClick()
        waitForIdle()
        onAllNodesWithText("Samwise Gamgee").assertCountEquals(0)
        onAllNodesWithText("Todd Mitchell").assertCountEquals(1)
        onAllNodesWithText("You").assertCountEquals(1)
        onNodeWithText("All").performClick()
        waitForIdle()
        onAllNodesWithText("Samwise Gamgee").assertCountEquals(1)
    }

    @Composable
    private fun ColumnScope.Reactions(horizontalInset: Dp = 0.dp) = PostReactions(
        reactions = roster,
        isLoading = false,
        ownerOdinId = "frodo.baggins.demo.rocks",
        summaryCounts = mapOf(heart to 2, laugh to 2, party to 2),
        displayNames = emptyMap(),
        onShowReactor = {},
        onContactClick = {},
        horizontalInset = horizontalInset,
    )

    private fun ComposeUiTest.save(name: String) {
        val image = onAllNodes(isRoot())[0].captureToImage().toAwtImage()
        val colors = HashSet<Int>()
        for (x in 0 until image.width step 5) for (y in 0 until image.height step 5) colors += image.getRGB(x, y)
        assertTrue(colors.size > 3, "$name rendered blank")
        ImageIO.write(image, "png", File(outDir, "$name.png"))
    }

    @Test
    fun aNonContactReactorShowsTheResolvedNameOnceItArrives() = runDesktopComposeUiTest(411, 800) {
        val stranger = "queralt.dominion.id"
        var names by mutableStateOf(emptyMap<OdinId, String>())
        val asked = mutableListOf<OdinId>()
        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                Surface {
                    Column {
                        PostReactions(
                            // A non-contact's row falls back to its domain.
                            reactions = listOf(ReactionDisplayItem(stranger, stranger, heart)),
                            isLoading = false,
                            ownerOdinId = null,
                            summaryCounts = null,
                            displayNames = names,
                            onShowReactor = { asked += it },
                            onContactClick = {},
                        )
                    }
                }
            }
        }
        waitForIdle()
        onAllNodesWithText(stranger).assertCountEquals(1)
        assertEquals(listOf(OdinId(stranger)), asked)
        names = mapOf(OdinId(stranger) to "Queralt Dominion")
        waitForIdle()
        onAllNodesWithText("Queralt Dominion").assertCountEquals(1)
        onAllNodesWithText(stranger).assertCountEquals(0)
        assertEquals(listOf(OdinId(stranger)), asked)
    }

    @Test fun reactionsDialogLight() = shot("reactions-dialog-1280-light", 1280, wide = true, dark = false)
    @Test fun reactionsDialogDark() = shot("reactions-dialog-1280-dark", 1280, wide = true, dark = true)
    @Test fun reactionsSheetLight() = shot("reactions-sheet-411-light", 411, wide = false, dark = false)
    @Test fun reactionsSheetDark() = shot("reactions-sheet-411-dark", 411, wide = false, dark = true)
}
