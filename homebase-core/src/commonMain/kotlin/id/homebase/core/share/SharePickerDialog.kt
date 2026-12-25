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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import id.homebase.resources.share_picker_moment
import id.homebase.resources.share_picker_moment_subtitle
import id.homebase.resources.share_picker_new_post
import id.homebase.resources.share_picker_new_post_subtitle
import id.homebase.resources.share_picker_new_webdrop
import id.homebase.resources.share_picker_new_webdrop_subtitle
import id.homebase.resources.share_picker_title
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private class PickerRow(val icon: ImageVector, val title: StringResource, val subtitle: StringResource)

private val pickerRows = mapOf(
    ShareDestination.Moments to PickerRow(Icons.Outlined.AutoAwesome, MR.string.share_picker_moment, MR.string.share_picker_moment_subtitle),
    ShareDestination.WebDrop to PickerRow(Icons.Outlined.Redeem, MR.string.share_picker_new_webdrop, MR.string.share_picker_new_webdrop_subtitle),
    ShareDestination.Feed to PickerRow(HomebaseIcons.RssFeedOutlined, MR.string.share_picker_new_post, MR.string.share_picker_new_post_subtitle),
    ShareDestination.Filesync to PickerRow(HomebaseIcons.FilesyncOutlined, MR.string.share_picker_filesync, MR.string.share_picker_filesync_subtitle),
    ShareDestination.Vault to PickerRow(Icons.Outlined.Lock, MR.string.share_picker_add_to_vault, MR.string.share_picker_add_to_vault_subtitle),
)

/** A row of [ShareSheet]. [onClick] runs once the sheet has closed, or during the tap when [inTap]: a browser allows a clipboard write only then. */
class ShareSheetRow(
    val icon: ImageVector,
    val title: String,
    val subtitle: String? = null,
    val enabled: Boolean = true,
    val inTap: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
fun shareDestinationRow(destination: ShareDestination, enabled: Boolean = true, onClick: () -> Unit): ShareSheetRow {
    val row = pickerRows.getValue(destination)
    return ShareSheetRow(row.icon, stringResource(row.title), stringResource(row.subtitle), enabled, onClick = onClick)
}

@Composable
fun SharePickerDialog(
    filesyncAvailable: Boolean,
    vaultAvailable: Boolean,
    offerFeed: Boolean,
    offerMoment: Boolean,
    onPick: (ShareDestination) -> Unit,
    onDismiss: () -> Unit,
) {
    val destinations = listOfNotNull(
        ShareDestination.Moments.takeIf { offerMoment },
        ShareDestination.WebDrop,
        ShareDestination.Feed.takeIf { offerFeed },
        ShareDestination.Filesync.takeIf { filesyncAvailable },
        ShareDestination.Vault.takeIf { vaultAvailable },
    )
    ShareSheet(
        title = stringResource(MR.string.share_picker_title),
        rows = destinations.map { shareDestinationRow(it) { onPick(it) } },
        onDismiss = onDismiss,
    )
}

@Composable
fun ShareSheet(title: String, rows: List<ShareSheetRow>, onDismiss: () -> Unit, header: @Composable () -> Unit = {}) {
    AdaptiveSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(top = if (isDialog) 0.dp else 8.dp, bottom = if (isDialog) 8.dp else 24.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            header()
            Spacer(Modifier.height(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(SegmentGap)) {
                rows.forEachIndexed { index, row ->
                    ListItem(
                        enabled = row.enabled,
                        supportingContent = row.subtitle?.let { subtitle -> @Composable { Text(subtitle) } },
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
                            .clickable(enabled = row.enabled) {
                                if (row.inTap) {
                                    row.onClick()
                                    dismiss()
                                } else {
                                    dismiss { onDismiss(); row.onClick() }
                                }
                            },
                    ) {
                        Text(row.title)
                    }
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
