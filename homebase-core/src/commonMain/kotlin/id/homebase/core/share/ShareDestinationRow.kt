package id.homebase.core.share

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Redeem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import id.homebase.resources.MR
import id.homebase.resources.share_picker_feed
import id.homebase.resources.share_picker_feed_subtitle
import id.homebase.resources.share_picker_filesync
import id.homebase.resources.share_picker_filesync_subtitle
import id.homebase.resources.share_picker_new_moment
import id.homebase.resources.share_picker_new_moment_subtitle
import id.homebase.resources.share_picker_new_webdrop
import id.homebase.resources.share_picker_new_webdrop_subtitle
import id.homebase.resources.share_picker_vault
import id.homebase.resources.share_picker_vault_subtitle
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private class DestinationLook(val icon: ImageVector, val title: StringResource, val subtitle: StringResource)

private fun ShareDestination.look() = when (this) {
    ShareDestination.WebDrop -> DestinationLook(Icons.Outlined.Redeem, MR.string.share_picker_new_webdrop, MR.string.share_picker_new_webdrop_subtitle)
    ShareDestination.Moments -> DestinationLook(Icons.Outlined.AutoAwesome, MR.string.share_picker_new_moment, MR.string.share_picker_new_moment_subtitle)
    ShareDestination.Filesync -> DestinationLook(Icons.Outlined.FolderOpen, MR.string.share_picker_filesync, MR.string.share_picker_filesync_subtitle)
    ShareDestination.Vault -> DestinationLook(Icons.Outlined.Lock, MR.string.share_picker_vault, MR.string.share_picker_vault_subtitle)
    ShareDestination.Feed -> DestinationLook(Icons.Outlined.DynamicFeed, MR.string.share_picker_feed, MR.string.share_picker_feed_subtitle)
    ShareDestination.Chat -> error("Chat is picked by conversation, not by a destination row")
}

@Composable
fun ShareDestinationRow(
    destination: ShareDestination,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    containerColor: Color = Color.Transparent,
) {
    val look = destination.look()
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = shape, color = containerColor, modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                modifier = Modifier.size(48.dp).background(colors.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(look.icon, contentDescription = null, tint = colors.onPrimaryContainer)
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(look.title), style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
                Text(stringResource(look.subtitle), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
    }
}
