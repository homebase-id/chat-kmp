package id.homebase.core.ui.screens.card

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.widget.ProvideOpenOverlays
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred

@OptIn(ExperimentalTestApi::class)
class ProfileCardLoadErrorTest {

    private var read = CompletableDeferred<List<ProfileAttribute>>()
    private var surface = Color.Unspecified
    private val host = ProfileCardViewModelTest.FakeHost().apply { isLoaded.value = false }

    private fun ComposeUiTest.screen(darkTheme: Boolean, design: String, sentCard: SentCard? = null, sheeted: Boolean = false): ProfileCardViewModel {
        val source = ProfileCardViewModelTest.FakeSource(
            ProfileCardViewModelTest().profile.filterNot { it.type == ProfileAttributeTypes.PHOTO },
        ).apply { liveCards = { read.await() } }
        val viewModel = ProfileCardViewModel(source) { host }
        viewModel.onDesignSelected(design)
        setContent {
            HomebaseTheme(darkTheme = darkTheme, updatesSystemChrome = false) {
                surface = MaterialTheme.colorScheme.surfaceContainer
                Surface {
                    ProvideOpenOverlays {
                        ProfileCardPager(
                            viewModel = viewModel,
                            onBack = {},
                            onEdit = {},
                            onChangeDesign = {},
                            onNewCard = {},
                            fullWindow = false,
                            onToggleFullWindow = null,
                            sheeted = sheeted,
                            sentCard = sentCard,
                        )
                    }
                }
            }
        }
        waitForIdle()
        return viewModel
    }

    private fun ComposeUiTest.failTheLoad() {
        read.completeExceptionally(IllegalStateException("offline"))
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(ERROR).fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
    }

    private fun ComposeUiTest.assertReadable(vararg texts: String) {
        val contrasts = texts.associateWith { text ->
            val colours = onNodeWithText(text, useUnmergedTree = true).captureToImage().colours()
            val background = colours.groupingBy { it }.eachCount().maxBy { it.value }.key
            colours.maxOf { contrast(it, background) }
        }
        assertTrue(contrasts.values.all { it >= READABLE }, "contrast against the background: $contrasts")
    }

    private fun ImageBitmap.colours(): List<Color> =
        toPixelMap().let { map -> (0 until height).flatMap { y -> (0 until width).map { x -> map[x, y] } } }

    private fun ComposeUiTest.groundArgb(): Int =
        onRoot().captureToImage().let { it.toPixelMap()[it.width / 2, it.height - 4].toArgb() }

    private fun assertErrorIsReadable(darkTheme: Boolean, design: String) = runDesktopComposeUiTest(width = 824, height = 1200) {
        screen(darkTheme, design)
        failTheLoad()
        System.getenv("CARD_SHOTS_DIR")?.let {
            ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(it, "error-dark-$darkTheme-$design.png"))
        }
        assertReadable(TITLE, ERROR, RETRY)
    }

    @Test
    fun aFailedLoadIsReadableInTheDarkTheme() = assertErrorIsReadable(darkTheme = true, CardDesign.LINKS)

    @Test
    fun aFailedLoadIsReadableInTheLightTheme() = assertErrorIsReadable(darkTheme = false, CardDesign.LINKS)

    @Test
    fun aFailedLoadIsReadableInTheLightThemeOverADarkDesign() = assertErrorIsReadable(darkTheme = false, CardDesign.POSTER)

    @Test
    fun theTitleIsReadableInTheDarkThemeWhileTheCardsLoad() = runDesktopComposeUiTest(width = 824, height = 1200) {
        screen(darkTheme = true, CardDesign.LINKS)
        assertReadable(TITLE)
    }

    @Test
    fun aRetryThatLoadsBringsTheCardsColourBack() = runDesktopComposeUiTest(width = 824, height = 1200) {
        val viewModel = screen(darkTheme = true, CardDesign.LINKS, sentCard = SentCard(circleId = null))
        failTheLoad()
        assertEquals(surface.toArgb(), groundArgb())

        read = CompletableDeferred(emptyList())
        onNodeWithText(RETRY).performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Edit").fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        val state = viewModel.uiState.value
        val cardArgb = state.cardBottomArgb ?: CardDesign.baseArgb(state.design)
        assertNotEquals(surface.toArgb(), cardArgb)
        assertEquals(cardArgb, groundArgb())
    }

    @Test
    fun onAPhoneAFailedLoadShowsTheErrorInTheOverviewAndARetryBringsTheCards() = runDesktopComposeUiTest(width = 824, height = 1200) {
        screen(darkTheme = false, CardDesign.LINKS, sheeted = true)
        failTheLoad()

        read = CompletableDeferred(emptyList())
        onNodeWithText(RETRY).performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Open Friends card").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, onAllNodesWithText(ERROR).fetchSemanticsNodes().size)
    }

    @Test
    fun aCardPageThatFailedBehindTheOverviewIsNotReportedOnceACardOpens() = runDesktopComposeUiTest(width = 824, height = 1200) {
        read.complete(emptyList())
        val viewModel = screen(darkTheme = false, CardDesign.LINKS, sheeted = true)
        viewModel.startHost()
        waitUntil(timeoutMillis = 10_000) { host.emitted.subscriptionCount.value > 0 }
        host.send(CardEvent.Error("offline"))
        // An unsupported page keeps the screen from composing the JVM's real webview.
        host.send(CardEvent.Error("no card page", unsupported = true))
        waitUntil(timeoutMillis = 10_000) { viewModel.uiState.value.cardUnsupported }

        onNodeWithContentDescription("Open Friends card").performClick()
        waitUntil(timeoutMillis = 10_000) { onAllNodesWithContentDescription("Edit").fetchSemanticsNodes().isNotEmpty() }
        waitForIdle()
        assertEquals(0, onAllNodesWithText("Couldn't show your card.").fetchSemanticsNodes().size)
    }

    private companion object {
        const val TITLE = "Your cards"
        const val ERROR = "Couldn't load your profile."
        const val RETRY = "Retry"
    }
}
