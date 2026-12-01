package id.homebase.core.util

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class SheetComposerInsetTest {

    private val imePx = mutableIntStateOf(0)
    private val navPx = 48

    private fun bottomInsets(px: () -> Int) = object : WindowInsets {
        override fun getLeft(density: Density, layoutDirection: LayoutDirection) = 0
        override fun getTop(density: Density) = 0
        override fun getRight(density: Density, layoutDirection: LayoutDirection) = 0
        override fun getBottom(density: Density) = px()
    }

    private fun composerBottom(sheetLifted: Boolean, check: (rowBottom: () -> Float) -> Unit) = runComposeUiTest {
        val ime = ImeOffsetState(
            imeInsets = bottomInsets { imePx.intValue },
            navBarInsets = bottomInsets { navPx },
            density = Density(1f),
        )
        val sheetIme = bottomInsets { if (sheetLifted) 0 else imePx.intValue }
        var rowBottom = 0f
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MaterialTheme {
                    val panel = rememberKeyboardPanelState(ime, hasSoftKeyboard = true)
                    val lift = if (sheetLifted) imePx.intValue.dp else 0.dp
                    Box(Modifier.size(400.dp, 600.dp).padding(bottom = lift)) {
                        Column(
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                .sheetComposerInset(panel, sheetIme),
                        ) {
                            Box(
                                Modifier.fillMaxWidth().height(100.dp)
                                    .onGloballyPositioned { rowBottom = it.boundsInRoot().bottom },
                            )
                            Box(Modifier.fillMaxWidth().keyboardPanelSlot(panel, keyboardHandledByHost = true))
                        }
                    }
                }
            }
        }
        waitForIdle()
        assertEquals(600f - navPx, rowBottom, "keyboard down: composer above the nav bar")
        imePx.intValue = navPx / 2
        waitForIdle()
        assertEquals(600f - navPx, rowBottom, "keyboard rising under the nav bar: composer holds still")
        imePx.intValue = 300
        waitForIdle()
        check { rowBottom }
    }

    // Android: the sheet stays put and reads the keyboard inside it.
    @Test
    fun composerRisesOnTheKeyboardInAnUnliftedSheet() = composerBottom(sheetLifted = false) { rowBottom ->
        assertEquals(600f - 300, rowBottom(), "keyboard up: composer directly on the keyboard")
    }

    // iOS: the sheet is lifted onto the keyboard and reads it as zero inside.
    @Test
    fun composerSitsOnTheKeyboardInALiftedSheet() = composerBottom(sheetLifted = true) { rowBottom ->
        assertEquals(600f - 300, rowBottom(), "keyboard up: composer directly on the keyboard, not twice above it")
    }
}
