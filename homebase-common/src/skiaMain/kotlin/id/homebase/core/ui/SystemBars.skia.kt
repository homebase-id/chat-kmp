package id.homebase.core.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize

@Composable
internal actual fun PlatformHideSystemBars(hidden: Boolean, onRevealed: () -> Unit) {}

@Composable
actual fun stableSystemBarsPadding(): PaddingValues {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val hidden by SystemBars.hidden.collectAsState()
    val live = with(WindowInsets.systemBars) { IntRect(getLeft(density, direction), getTop(density), getRight(density, direction), getBottom(density)) }
    val room = remember { BarRoom() }.at(live, LocalWindowInfo.current.containerSize, hidden)
    return WindowInsets(room.left, room.top, room.right, room.bottom).asPaddingValues()
}

/** Without a notch, iOS's safe area shrinks with the status bar: this keeps what it was, at the same window size. */
internal class BarRoom {
    private var shown = IntRect.Zero
    private var shownSize: IntSize? = null
    private var whileHidden: IntRect? = null

    fun at(live: IntRect, size: IntSize, hidden: Boolean): IntRect {
        if (hidden) whileHidden = live
        // The safe area grows back some frames after the bars are asked for.
        else if (size != shownSize || live != whileHidden) {
            shown = live
            shownSize = size
            whileHidden = null
        }
        return if (size == shownSize) shown else live
    }
}
