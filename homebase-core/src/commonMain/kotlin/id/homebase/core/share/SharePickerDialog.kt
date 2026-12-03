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
import id.homebase.resources.share_picker_add_to_vault
import id.homebase.resources.share_picker_add_to_vault_subtitle
import id.homebase.resources.share_picker_new_moment
import id.homebase.resources.share_picker_new_moment_subtitle
import id.homebase.resources.share_picker_new_webdrop
import id.homebase.resources.share_picker_new_webdrop_subtitle
import id.homebase.resources.share_picker_title
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private class PickerRow(val destination: ShareDestination, val title: StringResource, val subtitle: StringResource)

private val vaultRow = PickerRow(ShareDestination.Vault, MR.string.share_picker_add_to_vault, MR.string.share_picker_add_to_vault_subtitle)

private val pickerRows = listOf(
    PickerRow(ShareDestination.Moments, MR.string.share_picker_new_moment, MR.string.share_picker_new_moment_subtitle),
    PickerRow(ShareDestination.WebDrop, MR.string.share_picker_new_webdrop, MR.string.share_picker_new_webdrop_subtitle),
)

@Composable
fun SharePickerDialog(vaultActivated: Boolean, onPick: (ShareDestination) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.string.share_picker_title)) },
        text = {
            Column {
                (if (vaultActivated) pickerRows + vaultRow else pickerRows).forEach { row ->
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
