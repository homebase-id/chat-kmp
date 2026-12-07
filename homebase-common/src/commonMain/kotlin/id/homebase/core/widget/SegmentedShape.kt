package id.homebase.core.widget

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

val SegmentGap = 2.dp

private val outer = 20.dp
private val inner = 4.dp

/** One row of an M3 Expressive segmented list: round outer corners on the group's ends, tight ones between rows. */
fun segmentedShape(index: Int, count: Int): RoundedCornerShape {
    val top = if (index == 0) outer else inner
    val bottom = if (index == count - 1) outer else inner
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}
