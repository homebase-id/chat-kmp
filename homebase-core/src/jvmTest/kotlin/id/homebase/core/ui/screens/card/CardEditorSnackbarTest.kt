package id.homebase.core.ui.screens.card

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** The native card view paints over Compose on desktop, so a snackbar must never sit within the preview's bounds. */
@OptIn(ExperimentalTestApi::class)
class CardEditorSnackbarTest {

    private val public = ProfileCard(id = Uuid.random(), versionTag = Uuid.random(), audience = CardAudience.Public, design = CardDesign.LINKS)
    private val state = ProfileCardUiState(isCardReady = true, cards = listOf(public))

    @Test
    fun snackbarHostStaysOutsideThePreviewBeside() {
        var checked = 0
        for ((width, height) in listOf(820 to 1180, 1280 to 820)) {
            for (mode in EditorMode.entries) {
                runDesktopComposeUiTest(width = width * 2, height = height * 2) {
                    mainClock.autoAdvance = false
                    val host = SnackbarHostState()
                    setContent {
                        CompositionLocalProvider(LocalDensity provides Density(2f, 1f)) {
                            HomebaseTheme(darkTheme = false, updatesSystemChrome = false) {
                                CardExpressiveTheme {
                                    LaunchedEffect(Unit) { host.showSnackbar("Saved") }
                                    ProfileCardEditorContent(
                                        uiState = state,
                                        onBack = {},
                                        onSelect = {},
                                        onOption = { _, _ -> },
                                        onBlockOrder = {},
                                        onSave = {},
                                        mode = mode,
                                        snackbarHostState = host,
                                    ) { Box(Modifier.fillMaxSize().testTag("editor_preview")) }
                                }
                            }
                        }
                    }
                    mainClock.advanceTimeBy(1_500L)
                    val snackbar = onNodeWithTag("editor_snackbar").fetchSemanticsNode().boundsInRoot
                    assertTrue(snackbar.width > 0f, "snackbar shown at $width x $height $mode")
                    val preview = onAllNodesWithTag("editor_preview").fetchSemanticsNodes().firstOrNull()?.boundsInRoot ?: return@runDesktopComposeUiTest
                    checked++
                    assertFalse(snackbar.overlaps(preview), "snackbar $snackbar overlaps preview $preview at $width x $height $mode")
                }
            }
        }
        assertTrue(checked >= 3, "only $checked layouts showed a preview")
    }
}
