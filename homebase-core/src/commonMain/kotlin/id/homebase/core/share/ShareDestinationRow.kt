package id.homebase.core.share

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Redeem
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import id.homebase.core.ui.screens.card.groupedShape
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

private class DestinationLook(
    val icon: ImageVector,
    val title: StringResource,
    val subtitle: StringResource,
    val badge: RoundedPolygon,
    val container: (ColorScheme) -> Color,
    val content: (ColorScheme) -> Color,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun ShareDestination.look() = when (this) {
    ShareDestination.Moments -> DestinationLook(Icons.Outlined.AutoAwesome, MR.string.share_picker_new_moment, MR.string.share_picker_new_moment_subtitle, MaterialShapes.Sunny, { it.tertiaryContainer }, { it.onTertiaryContainer })
    ShareDestination.WebDrop -> DestinationLook(Icons.Outlined.Redeem, MR.string.share_picker_new_webdrop, MR.string.share_picker_new_webdrop_subtitle, MaterialShapes.Cookie4Sided, { it.primaryContainer }, { it.onPrimaryContainer })
    ShareDestination.Filesync -> DestinationLook(Icons.Outlined.FolderOpen, MR.string.share_picker_filesync, MR.string.share_picker_filesync_subtitle, MaterialShapes.Cookie6Sided, { it.secondaryContainer }, { it.onSecondaryContainer })
    ShareDestination.Vault -> DestinationLook(Icons.Outlined.Lock, MR.string.share_picker_vault, MR.string.share_picker_vault_subtitle, MaterialShapes.Square, { it.primary }, { it.onPrimary })
    ShareDestination.Feed -> DestinationLook(Icons.Outlined.DynamicFeed, MR.string.share_picker_feed, MR.string.share_picker_feed_subtitle, MaterialShapes.Flower, { it.tertiary }, { it.onTertiary })
    ShareDestination.Chat -> error("Chat is picked by conversation, not by a destination row")
}

private val destinationOrder = listOf(ShareDestination.Moments, ShareDestination.WebDrop, ShareDestination.Filesync, ShareDestination.Vault, ShareDestination.Feed)

/** The app destinations a share can go to, as one group in a fixed order, so every picker lists them alike. */
@Composable
fun ShareDestinationGroup(
    destinations: List<ShareDestination>,
    onPick: (ShareDestination) -> Unit,
    containerColor: Color,
    modifier: Modifier = Modifier,
) {
    val shown = destinations.sortedBy(destinationOrder::indexOf)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        shown.forEachIndexed { index, destination ->
            // Not a Surface: one in the surface colour takes on the dialog's tonal elevation and vanishes into it.
            val shape = groupedShape(index, shown.size)
            Box(Modifier.fillMaxWidth().clip(shape).background(containerColor, shape).clickable(role = Role.Button) { onPick(destination) }) {
                ShareDestinationRow(destination)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ShareDestinationRow(destination: ShareDestination) {
    val look = destination.look()
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier.size(48.dp).background(look.container(colors), look.badge.toShape()),
            contentAlignment = Alignment.Center,
        ) {
            Icon(look.icon, contentDescription = null, tint = look.content(colors))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(look.title), style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            Text(stringResource(look.subtitle), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
    }
}
