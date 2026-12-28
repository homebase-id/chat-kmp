package id.homebase.core.ui.screens.moments

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.uuid.Uuid

internal object MomentsLayoutSpec {
    val FeedMaxWidth = 600.dp
    val SelectionRingWidth = 3.dp
    val SelectionInset = 8.dp
    val FeedBottomPadding = 112.dp
    val DetailPaneMargin = 24.dp
    // Holds the resize divider; the feed cards' own 16dp inset sits on its other side.
    val DetailPaneGutter = 16.dp
    val FeedPaneResizeStep = 24.dp
    val DetailStageInset = 12.dp
    val DockedCommentsRailWidth = CommentsRailWidth
    val MinDetailMediaWidth = 300.dp
    val DetailPaneMinWidth = 380.dp + DockedCommentsRailWidth + MinDetailMediaWidth

    // How far the divider may squeeze either pane once the split is showing.
    val FeedPaneDragMinWidth = 280.dp
    val DetailPaneDragMinWidth = 460.dp
    val DockedRailMinWidth = 240.dp
    const val DockedRailWidthFraction = 0.45f

    fun showsDetailPane(availableWidth: Dp): Boolean = availableWidth >= DetailPaneMinWidth

    fun feedColumnInset(feedWidth: Dp): Dp = ((feedWidth - FeedMaxWidth) / 2).coerceAtLeast(0.dp)

    fun dockedRailWidth(detailWidth: Dp): Dp =
        ((detailWidth - DetailStageInset) * DockedRailWidthFraction)
            .coerceIn(DockedRailMinWidth, DockedCommentsRailWidth)

    fun feedPaneWidthRange(availableWidth: Dp): ClosedRange<Dp> =
        FeedPaneDragMinWidth..maxOf(FeedPaneDragMinWidth, availableWidth - DetailPaneDragMinWidth)

    fun feedPaneWidth(availableWidth: Dp, preferred: Dp? = null): Dp =
        (preferred ?: FeedPaneDragMinWidth).coerceIn(feedPaneWidthRange(availableWidth))

    fun resolveSelection(current: Uuid?, newestFirstIds: List<Uuid>): Uuid? =
        if (current != null && current in newestFirstIds) current else newestFirstIds.firstOrNull()
}
