package id.homebase.core.ui.screens.vault

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import id.homebase.core.ui.screens.vault.model.VaultSection
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.vault_share_no_section
import id.homebase.resources.vault_share_pick_section
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
@Composable
internal fun VaultShareSectionDialog(
    sections: List<VaultSection>,
    onPick: (Uuid) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.string.vault_share_pick_section)) },
        text = {
            Column {
                if (sections.isEmpty()) Text(stringResource(MR.string.vault_share_no_section))
                sections.forEach { section ->
                    ListItem(
                        headlineContent = { Text(section.title) },
                        modifier = Modifier.clickable { onPick(section.sectionId) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(MR.string.cancel)) } },
    )
}
