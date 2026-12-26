package id.homebase.core.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange

/** The release position, or null once the gesture moves past slop, adds a pointer, or is claimed by another detector. */
suspend fun AwaitPointerEventScope.awaitUpWithinSlop(down: PointerInputChange): Offset? {
    val slop = viewConfiguration.touchSlop
    while (true) {
        val event = awaitPointerEvent()
        if (event.changes.size > 1 || event.changes.any { it.isConsumed }) return null
        val change = event.changes.firstOrNull { it.id == down.id } ?: return null
        if (!change.pressed) return change.position
        if ((change.position - down.position).getDistance() > slop) return null
    }
}
