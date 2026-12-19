package id.homebase.core.util

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon

private val EastWestResize = PointerIcon("ew-resize")

actual fun Modifier.horizontalResizeCursor(): Modifier = pointerHoverIcon(EastWestResize)
