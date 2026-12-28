package id.homebase.core.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo

@Composable
internal actual fun PlatformHideSystemBars(hidden: Boolean, onRevealed: () -> Unit) {}

@Composable
actual fun stableSystemBarsPadding(): PaddingValues = WindowInsets.systemBars.largestAtThisWindowSize()

// Without a notch, iOS's safe area shrinks with the status bar.
@Composable
internal fun WindowInsets.largestAtThisWindowSize(): PaddingValues {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val seen = remember(LocalWindowInfo.current.containerSize, density, direction) { IntArray(4) }
    seen[0] = maxOf(seen[0], getLeft(density, direction))
    seen[1] = maxOf(seen[1], getTop(density))
    seen[2] = maxOf(seen[2], getRight(density, direction))
    seen[3] = maxOf(seen[3], getBottom(density))
    return WindowInsets(seen[0], seen[1], seen[2], seen[3]).asPaddingValues()
}
