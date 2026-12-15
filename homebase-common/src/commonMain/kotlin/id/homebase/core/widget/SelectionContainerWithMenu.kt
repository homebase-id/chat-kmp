package id.homebase.core.widget

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuDropdownProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned

/**
 * [SelectionContainer] whose right-click calls [onContextMenu] with the pointer position, in the content's own
 * and in root coordinates, in place of the platform text menu; the same on all four platforms. Needs
 * `ComposeFoundationFlags.isNewContextMenuEnabled`, which the desktop, web and iOS entry points set.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SelectionContainerWithMenu(
    onContextMenu: (position: Offset, positionInRoot: Offset) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val router = remember { MenuRouter() }
    router.onContextMenu = onContextMenu
    CompositionLocalProvider(LocalTextContextMenuDropdownProvider provides router) {
        SelectionContainer(modifier.onGloballyPositioned { router.coordinates = it }, content)
    }
}

@OptIn(ExperimentalFoundationApi::class)
private class MenuRouter : TextContextMenuProvider {
    var coordinates: LayoutCoordinates? = null
    var onContextMenu: (Offset, Offset) -> Unit = { _, _ -> }

    override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
        val coordinates = coordinates?.takeIf { it.isAttached } ?: return
        onContextMenu(dataProvider.position(coordinates), dataProvider.position(coordinates.findRootCoordinates()))
    }
}
