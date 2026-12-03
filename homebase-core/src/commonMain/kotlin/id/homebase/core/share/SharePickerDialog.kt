package id.homebase.core.share

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.share_picker_new_moment
import id.homebase.resources.share_picker_new_moment_subtitle
import id.homebase.resources.share_picker_new_post
import id.homebase.resources.share_picker_new_post_subtitle
import id.homebase.resources.share_picker_new_webdrop
import id.homebase.resources.share_picker_new_webdrop_subtitle
import id.homebase.resources.share_picker_title
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private class PickerRow(val destination: ShareDestination, val title: StringResource, val subtitle: StringResource)

private val pickerRows = listOf(
    PickerRow(ShareDestination.Moments, MR.string.share_picker_new_moment, MR.string.share_picker_new_moment_subtitle),
    PickerRow(ShareDestination.Feed, MR.string.share_picker_new_post, MR.string.share_picker_new_post_subtitle),
    PickerRow(ShareDestination.WebDrop, MR.string.share_picker_new_webdrop, MR.string.share_picker_new_webdrop_subtitle),
)

@Composable
fun SharePickerDialog(feedEnabled: Boolean, onPick: (ShareDestination) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.string.share_picker_title)) },
        text = {
            Column {
                pickerRows.filter { feedEnabled || it.destination != ShareDestination.Feed }.forEach { row ->
                    ListItem(
                        headlineContent = { Text(stringResource(row.title)) },
                        supportingContent = { Text(stringResource(row.subtitle)) },
                        modifier = Modifier.clickable { onPick(row.destination) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(MR.string.cancel)) } },
    )
}
