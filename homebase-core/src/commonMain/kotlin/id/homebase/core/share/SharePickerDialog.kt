package id.homebase.core.share

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Redeem
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import id.homebase.core.ui.assets.FilesyncOutlined
import id.homebase.core.ui.assets.HomebaseIcons
import id.homebase.core.ui.assets.RssFeedOutlined
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.core.widget.SegmentGap
import id.homebase.core.widget.segmentedShape
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.share_picker_add_to_vault
import id.homebase.resources.share_picker_add_to_vault_subtitle
import id.homebase.resources.share_picker_filesync
import id.homebase.resources.share_picker_filesync_subtitle
import id.homebase.resources.share_picker_new_moment
import id.homebase.resources.share_picker_new_moment_subtitle
import id.homebase.resources.share_picker_new_post
import id.homebase.resources.share_picker_new_post_subtitle
import id.homebase.resources.share_picker_new_webdrop
import id.homebase.resources.share_picker_new_webdrop_subtitle
import id.homebase.resources.share_picker_title
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private class PickerRow(
    val destination: ShareDestination,
    val icon: ImageVector,
    val title: StringResource,
    val subtitle: StringResource,
)

private val pickerRows = listOf(
    PickerRow(ShareDestination.Moments, Icons.Outlined.AutoAwesome, MR.string.share_picker_new_moment, MR.string.share_picker_new_moment_subtitle),
    PickerRow(ShareDestination.WebDrop, Icons.Outlined.Redeem, MR.string.share_picker_new_webdrop, MR.string.share_picker_new_webdrop_subtitle),
)

private val feedRow =
    PickerRow(ShareDestination.Feed, HomebaseIcons.RssFeedOutlined, MR.string.share_picker_new_post, MR.string.share_picker_new_post_subtitle)

private val filesyncRow =
    PickerRow(ShareDestination.Filesync, HomebaseIcons.FilesyncOutlined, MR.string.share_picker_filesync, MR.string.share_picker_filesync_subtitle)

private val vaultRow =
    PickerRow(ShareDestination.Vault, Icons.Outlined.Lock, MR.string.share_picker_add_to_vault, MR.string.share_picker_add_to_vault_subtitle)

@Composable
fun SharePickerDialog(
    filesyncAvailable: Boolean,
    vaultAvailable: Boolean,
    offerFeed: Boolean,
    onPick: (ShareDestination) -> Unit,
    onDismiss: () -> Unit,
) {
    val rows = pickerRows + listOfNotNull(
        feedRow.takeIf { offerFeed },
        filesyncRow.takeIf { filesyncAvailable },
        vaultRow.takeIf { vaultAvailable },
    )
    AdaptiveSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(top = if (isDialog) 0.dp else 8.dp, bottom = if (isDialog) 8.dp else 24.dp),
        ) {
            Text(
                text = stringResource(MR.string.share_picker_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Spacer(Modifier.height(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                rows.forEachIndexed { index, row ->
                    // The new ListItem changes the layout: needs checking on phone and desktop.
                    @Suppress("DEPRECATION")
                    ListItem(
                        headlineContent = { Text(stringResource(row.title)) },
                        supportingContent = { Text(stringResource(row.subtitle)) },
                        leadingContent = {
                            Box(
                                modifier = Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(row.icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = HomebaseTheme.extendedColors.neutralSurface),
                        modifier = Modifier
                            .clip(segmentedShape(index, rows.size))
                            .clickable { dismiss { onPick(row.destination) } },
                    )
                }
            }
            if (isDialog) {
                TextButton(onClick = { dismiss() }, modifier = Modifier.align(Alignment.End).padding(top = 8.dp)) {
                    Text(stringResource(MR.string.cancel))
                }
            }
        }
    }
}
