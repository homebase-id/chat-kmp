package id.homebase.photobase.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import id.homebase.resources.MR
import id.homebase.resources.photobase_gallery_more
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

internal typealias OverflowMenuItem = @Composable (label: StringResource, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) -> Unit

// Material 3 keeps three actions in the bar; the rest go in a menu, which closes before each runs.
@Composable
internal fun OverflowMenu(items: @Composable (item: OverflowMenuItem) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(MR.string.photobase_gallery_more))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            items { label, icon, enabled, onClick ->
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    leadingIcon = { Icon(icon, contentDescription = null) },
                    enabled = enabled,
                    onClick = {
                        menu = false
                        onClick()
                    },
                )
            }
        }
    }
}
